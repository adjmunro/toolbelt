package nz.adjmunro.toolbelt.verticalmap

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import nz.adjmunro.toolbelt.verticalmap.library.LIBRARIES
import nz.adjmunro.toolbelt.verticalmap.library.LibraryRule
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** How long one search for what uses something may take, unless the caller says otherwise. */
val SEARCH_LIMIT: Duration = 5.seconds

/**
 * What the function, property or class at [offset] in [file] connects to, from network and storage up to the UI. Null if
 * there is none, as in the middle of the imports. The rules are in [Walk] and in `docs/vertical-map-study.md`.
 *
 * Waits for indexing to finish and can be cancelled at any time. It reads the code in many short read actions, so typing
 * can go on, and a file that changes in the meantime counts as it is when it is read.
 *
 * [limit] is for what one function uses or is used by, and doesn't count the time that indexing takes. When it runs out, the
 * map keeps what it has found, and the box says that there may be more. Null lets every search finish.
 *
 * It can't see:
 * - event buses, results of fragments, what fills a key-value store, and what a repository only keeps in memory
 * - which route of a server a path belongs to
 * - what a library without a rule does
 * - inside a Java class, Swift code that uses a shared class, and any build variant but the selected one
 * - an implementation of an interface that is only a lambda or an object without a name
 * - calls by operator, such as `books + book`, and `invoke` on something whose type is only inferred from a function
 * - a definition in Koin or Dagger that doesn't name the type it provides
 * - what a ViewModel sends as an event, through a `Channel` or a `SharedFlow`
 *
 * It doesn't close or fold boxes when there are many, and can't start from a DTO.
 */
suspend fun verticalMap(project: Project, file: VirtualFile, offset: Int, limit: Duration? = SEARCH_LIMIT): VerticalMap? =
    verticalMap(project, file, offset, limit, onRead = {})

/** [onRead] is called before each read action, for tests that change the code in between. They can add [libraries] too. */
internal suspend fun verticalMap(
    project: Project, file: VirtualFile, offset: Int, limit: Duration?, libraries: List<LibraryRule> = LIBRARIES, onRead: () -> Unit,
): VerticalMap? =
    withContext(Dispatchers.Default) {
        // Answers are shared between paths. One path that runs out of time must not take them from the others.
        val scope = CoroutineScope(currentCoroutineContext() + SupervisorJob(currentCoroutineContext().job))
        try {
            val code = Code(project, scope, libraries, onRead)
            code.findTestModules()
            code.startAt(file, offset)?.let { MapMaker(code, Walk(code, limit), limit).make(it) }
        } finally {
            scope.cancel()
        }
    }

/** Finds out where to start, and puts what the walk brings back into boxes. */
private class MapMaker(private val code: Code, private val walk: Walk, private val limit: Duration?) {
    suspend fun make(start: Code.Start): VerticalMap {
        val definition = code.definitionAt(start)
        val steps: Set<Step>
        val name: String
        if (definition != null) {
            // The caret is where DI says how to make something, and that something is what the user means.
            val types = definition.makes.ifEmpty { definition.provides }
            steps = types.flatMapTo(LinkedHashSet()) { classSteps(it) }
            name = definition.provides.first().name
        } else {
            steps = startSteps(start.member)
            name = start.link.name
        }
        val drawing = walk.draw(steps, isClass = definition != null || start.member.isInit)
        val boxes = boxes(drawing, steps)
        val shown = boxes.mapTo(HashSet()) { it.name }
        val arrows = drawing.arrows.entries.groupBy({ it.key.first.name to it.key.second.name }, { it.value })
            .filterKeys { (from, to) -> from in shown && to in shown }
            .map { (ends, isDashed) -> MapArrow(ends.first, ends.second, isDashed.all { it }) }
        val states = drawing.steps.filter { walk.part(it.place) == Part.VIEW_MODEL }.mapNotNullTo(HashSet()) { code.stateOf(it.member) }
        val data = drawing.steps.filter { walk.part(it) >= Part.MIDDLE }.flatMap { step -> code.within(limit) { code.data(step) }.orEmpty() }
            .filter { it.isCertain || it.link.name !in states }.map { it.link }.distinctBy { it.name }
        return VerticalMap(name, boxes, arrows.sortedWith(compareBy({ it.from }, { it.to })), data.sortedBy { it.name })
    }

    /** A class starts from everything it has. An interface stands for whatever implements it. */
    private suspend fun startSteps(member: Member): Set<Step> {
        val place = member.writtenIn
        return when {
            member.isInit -> classSteps(place)
            !place.isClass -> code.actuals(member).ifEmpty { listOf(member) }.mapTo(LinkedHashSet()) { Step(it.writtenIn, it) }
            member.isAbstract -> walk.startsFor(member).toSet()
            else -> setOf(Step(place, member))
        }
    }

    /** Without properties that only hold an object, as nothing leads on from those. */
    private suspend fun classSteps(type: Place): Set<Step> =
        walk.startsFor(type).flatMapTo(LinkedHashSet()) { place ->
            val steps = code.steps(place)
            steps.filter { it.member.hasCode || it.member.isAbstract || code.isState(it.member) }.ifEmpty { steps.filter { it.member.isInit } }
        }

    private suspend fun boxes(drawing: Walk.Drawing, start: Set<Step>): List<MapBox> {
        val places = drawing.steps.groupBy { it.place.name }.toSortedMap()
        // A class that leads nowhere is still what the user asked for.
        for (step in start) places.putIfAbsent(step.place.name, emptyList())
        return places.map { (name, steps) ->
            val box = steps.map { it.place }.ifEmpty { start.map { it.place }.filter { it.name == name } }.distinct()
            val provided = box.filter { it.isClass }.flatMap { place -> code.within(limit) { providers(place) }.orEmpty() }
            val interfaces = box.flatMap { place -> drawing.interfaces[place].orEmpty().filter { it in code.parents(place) } }.map { it.name }.toSet()
            val byDi = provided.flatMap { it.second }.map { it.name }.toSet()
            MapBox(
                name = name,
                part = steps.map { walk.part(it) }.minOrNull() ?: walk.part(box.first()),
                interfaces = (interfaces.intersect(byDi).ifEmpty { byDi }.ifEmpty { interfaces } - name).sorted(),
                functions = steps.filter { it.place.isClass && !it.member.isInit }.groupBy({ it.member.name!! }, { it.member.code })
                    .map { (function, code) -> MapFunction(function, code.distinct()) }.sortedBy { it.name },
                labels = labels(provided.map { it.first }),
                openedBy = box.flatMap { drawing.openedBy[it].orEmpty() }.distinctBy { it.name }.sortedBy { it.name },
                notes = box.flatMapTo(LinkedHashSet()) { drawing.notes[it].orEmpty() }.toList(),
                code = box.map { it.code },
            )
        }.sortedWith(compareBy({ it.part }, { it.name }))
    }

    /** The definitions that give [place] to others, each with the interfaces it goes by there. */
    private suspend fun providers(place: Place): List<Pair<Definition, List<Place>>> =
        (listOf(place) + code.parents(place)).flatMap { type -> code.definitions(type).filter { type == place || place in it.makes || place in it.wraps } }.distinct()
            .map { definition -> definition to definition.provides.filter { it != place && it in code.parents(place) } }

    /** The one that puts the object together, rather than those that only pass it on. */
    private fun labels(definitions: List<Definition>): List<CodeLink> {
        val known = definitions.filterNot { it.passesOn }.ifEmpty { definitions }
        return known.filter { it.isMaker }.ifEmpty { known }.map { it.label }.distinctBy { it.name }.sortedBy { it.name }
    }
}
