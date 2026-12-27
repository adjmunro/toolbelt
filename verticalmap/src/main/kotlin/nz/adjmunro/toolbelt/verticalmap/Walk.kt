package nz.adjmunro.toolbelt.verticalmap

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.firstOrNull
import nz.adjmunro.toolbelt.verticalmap.library.LOGGER_WORDS
import nz.adjmunro.toolbelt.verticalmap.library.REPORTER_WORDS
import nz.adjmunro.toolbelt.verticalmap.library.isLogger
import nz.adjmunro.toolbelt.verticalmap.library.isPlumbing
import nz.adjmunro.toolbelt.verticalmap.library.isReporter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.time.Duration

/**
 * Follows the code from the start, up to what uses it and down to what it uses. Every rule about where to go and what to
 * keep is in here, with the numbers they have in `docs/vertical-map-study.md`. [Code] knows how to ask the IDE.
 */
internal class Walk(
    private val code: Code,
    /**
     * How long the search from one step may take, in either direction, and any other question about one class. Null for as
     * long as it needs. What it has found until then stays, and the box says that there may be more.
     */
    private val limit: Duration?,
) {
    /** Where a step leads. */
    private class Links(
        val to: List<Link> = emptyList(),
        /** Whether the path may end here. Rules 4 and 5 */
        val isEnd: Boolean = false,
        val reach: Set<Reach> = emptySet(),
        val notes: Set<MapNote> = emptySet(),
        val openedBy: List<CodeLink> = emptyList(),
        /** For each interface with too many implementations, what all of them have for the call. Rule 10 */
        val unclear: Map<Place, List<Step>> = emptyMap(),
    ) {
        fun with(more: List<Link>, isComplete: Boolean = true) =
            if (isComplete) Links(to + more, isEnd, reach, notes, openedBy, unclear) else Links(to + more, isEnd = true, reach, notes + MapNote.MoreUses, openedBy, unclear)
    }

    private class Link(
        val step: Step,
        /** The interface that the code names, if that isn't the class it leads to. */
        val through: Place? = null,
        val isDashed: Boolean = false,
        /** What is on the way, inside the same class. */
        val via: List<Step> = emptyList(),
    )

    /** Everything on the map, before it is put into boxes. */
    class Drawing {
        val steps = LinkedHashSet<Step>()
        val arrows = LinkedHashMap<Pair<Place, Place>, Boolean>()

        /** Each step with where it leads, inside a class as well. */
        val calls = LinkedHashSet<Pair<Step, Step>>()
        var leadsNowhere = false
        val interfaces = HashMap<Place, MutableSet<Place>>()
        val notes = HashMap<Place, MutableSet<MapNote>>()
        val openedBy = HashMap<Place, List<CodeLink>>()
        val reach = HashMap<Step, Set<Reach>>()

        fun add(from: Step, to: Step, isDashed: Boolean, via: List<Step> = emptyList()) {
            steps += from
            steps += to
            steps += via
            calls += (listOf(from) + via + to).zipWithNext()
            if (from.place.name != to.place.name) arrows.merge(from.place to to.place, isDashed) { old, new -> old && new }
        }
    }

    /** [isClass] is for a start in a whole class, with a step for each thing it has. */
    suspend fun draw(start: Set<Step>, isClass: Boolean): Drawing = coroutineScope {
        this@Walk.start = start
        // Rule 1: up from the start and down from the start, and never from one into the other.
        val up = async { explore(start, ::above).also { joinScreens(it) } }
        val down = async { exploreDown(start).also { joinViewModels(it); noteUnclear(it) } }
        val drawing = Drawing()
        // Every function of a DAO or a Fragment is an end. If the start is the whole class, only those with a path count.
        // Something private that leads nowhere itself, such as a cache, only helps the others.
        val helpers = if (isClass) start.filterTo(HashSet()) { step -> code.isPrivate(step.member) && step !in down.await().kept() } else emptySet()
        addKept(drawing, up.await(), isUp = true, up.await().kept(except = if (isClass) start.filterTo(HashSet()) { isStarted(it.place) } else emptySet()) - helpers)
        addKept(drawing, down.await(), isUp = false, down.await().kept(except = if (isClass) start.filterTo(HashSet()) { part(it) == Part.END } else emptySet()))
        for ((step, links) in up.await()) if (step in start && links.openedBy.isNotEmpty()) drawing.openedBy[step.place] = links.openedBy
        // A class is there with whatever leads somewhere. A function is there because the user asked for it.
        if (!isClass) drawing.steps += start
        for (step in start) if (down.await().keptFrom(step).isEmpty()) followArguments(step, drawing)
        fillTables(drawing)
        if (drawing.steps.mapTo(HashSet()) { it.place.name }.minus(start.mapTo(HashSet()) { it.place.name }).isEmpty()) showNeighbours(start, drawing)
        drawing
    }

    private var start = emptySet<Step>()

    // Following links

    /** What can be reached from [start], and where each step of it leads. */
    private suspend fun explore(start: Collection<Step>, next: suspend (Step) -> Links): MutableMap<Step, Links> =
        LinkedHashMap<Step, Links>().also { exploreInto(it, start, next) }

    /** The way down from [start], with rule 4 for the classes that [standIn] for network or storage. */
    private suspend fun exploreDown(start: Collection<Step>): MutableMap<Step, Links> = explore(start, ::below).also { standIn(it) }

    private suspend fun exploreInto(found: MutableMap<Step, Links>, start: Collection<Step>, next: suspend (Step) -> Links) {
        var open = start.filterNotTo(LinkedHashSet()) { it in found }
        while (open.isNotEmpty()) {
            val links = coroutineScope { open.map { async { next(it) } }.awaitAll() }
            open.zip(links).forEach { (step, itsLinks) -> found[step] = itsLinks }
            open = links.flatMapTo(LinkedHashSet()) { it.to.map(Link::step) }.apply { removeAll(found.keys) }
        }
    }

    /** Rule 5: only what leads to an end. That takes out buttons, themes and loggers. */
    private fun Map<Step, Links>.kept(except: Set<Step> = emptySet(), isEnd: (Step, Links) -> Boolean = { _, links -> links.isEnd }): Set<Step> {
        val before = HashMap<Step, MutableList<Step>>()
        for ((step, links) in this) for (link in links.to) before.getOrPut(link.step, ::ArrayList) += step
        val kept = LinkedHashSet<Step>()
        val open = ArrayDeque(filter { (step, links) -> isEnd(step, links) && step !in except }.keys)
        while (open.isNotEmpty()) {
            val step = open.removeFirst()
            if (kept.add(step)) open += before[step].orEmpty()
        }
        return kept
    }

    private fun Map<Step, Links>.keptFrom(step: Step): List<Link> {
        val kept = kept()
        return this[step]?.to.orEmpty().filter { it.step in kept }
    }

    private fun addKept(drawing: Drawing, found: Map<Step, Links>, isUp: Boolean, kept: Set<Step> = found.kept()) {
        for ((step, links) in found) {
            if (step !in kept) continue
            drawing.steps += step
            drawing.reach[step] = links.reach
            if (links.notes.isNotEmpty()) drawing.notes.getOrPut(step.place, ::HashSet) += links.notes
            if (links.openedBy.isNotEmpty()) drawing.openedBy[step.place] = links.openedBy
            for (link in links.to) {
                if (link.step !in kept) continue
                val (from, to) = if (isUp) link.step to step else step to link.step
                drawing.add(from, to, link.isDashed, link.via)
                if (link.through != null && link.through != to.place) drawing.interfaces.getOrPut(to.place, ::LinkedHashSet) += link.through
            }
        }
    }

    // Parts

    private val parts = ConcurrentHashMap<Place, Part>()

    /** The first that fits, whatever the class is called and wherever it is. */
    suspend fun part(place: Place): Part = parts[place] ?: when {
        place.outer != null -> part(place.outer)
        isUi(place) -> Part.UI
        isViewModel(place) || isShared(place) && !isUsedBelow(place) -> Part.VIEW_MODEL
        code.reach(place) != null -> Part.END
        else -> Part.MIDDLE
    }.also { parts[place] = it }

    private val partsOfSteps = ConcurrentHashMap<Step, Part>()

    /**
     * The same for one of its functions. A repository that keeps a token in its preferences is not at the bottom of the map if
     * it also asks the network, so with a key-value store it depends on what the function does.
     */
    suspend fun part(step: Step): Part = partsOfSteps[step] ?: part(step.place).let { part ->
        if (part == Part.END && reach(step.place) == Reach.SETTINGS && code.within(limit) { leadsElsewhere(step) } == true) Part.MIDDLE else part
    }.also { partsOfSteps[step] = it }

    /** Whether it uses any other class, near or far, that is a possible end. This is for finding the part, so it can't ask for those. */
    private suspend fun leadsElsewhere(start: Step): Boolean =
        leadsTo(start.place, listOf(start)) { target, use -> if (use != null) !isPlumbing(use.call) || code.libraries.any { it.reach(use.call) != null } else code.reach(target) != null }

    /** Whether the way down from [start], in [place], comes to another class that [isEnd], or to one with such a call. */
    private suspend fun leadsTo(place: Place, start: Collection<Step>, isEnd: suspend (Place, LibraryUse?) -> Boolean): Boolean {
        val seen = HashSet<Step>()
        var open = start
        while (open.isNotEmpty()) {
            seen += open
            val next = LinkedHashSet<Step>()
            for (step in open) for (use in code.uses(step)) when (use) {
                is LibraryUse -> if (step.place.name != place.name && isEnd(step.place, use)) return true
                is OwnUse -> if (!use.hasBlock) for (link in allTargets(step, use).links) {
                    val target = link.step.place
                    if (target.name == place.name) next += link.step
                    else if (!isUi(target.outer ?: target) && !isViewModel(target)) if (isEnd(target, null)) return true else next += link.step
                }
            }
            open = next - seen
        }
        return false
    }

    private val reporters = ConcurrentHashMap<Place, Boolean>()

    /**
     * Rule 5: the app's own crash reporter, analytics, logger or image loader. It hands on what it is given, nothing comes
     * back, and it reaches nothing else but preferences. Those may only say whether the user agreed.
     */
    private suspend fun handsOver(place: Place): Boolean = reporters[place] ?: run {
        if (!place.isClass || place.isAbstract || isUi(place) || isViewModel(place)) return@run false
        val isReporter = code.mentions(place, REPORTER_WORDS)
        if (!isReporter && !code.mentions(place, LOGGER_WORDS)) return@run false
        val steps = code.steps(place)
        val functions = steps.filter { !it.member.isInit && it.member.hasCode }
        // Everyone writes to the log, so for that it has to be all that the class does.
        val isTold = isReporter && functions.any { tells(it, LibraryCall::isReporter) } ||
            functions.any { !code.isPrivate(it.member) } && functions.all { code.isPrivate(it.member) || tells(it, LibraryCall::isLogger) }
        isTold && steps.none { step -> code.uses(step).any { it is LibraryUse && isData(it) } } &&
            !leadsTo(place, steps) { target, use -> if (use != null) isData(use) else code.reach(target).let { it == Reach.NETWORK || it == Reach.STORAGE } }
    }.also { reporters[place] = it }

    /** Whether a call goes to a network, a table, a worker, or a library that nobody has a rule for. */
    private suspend fun isData(use: LibraryUse): Boolean =
        !isPlumbing(use.call) || code.libraries.any { library -> library.reach(use.call).let { it == Reach.NETWORK || it == Reach.STORAGE } } || use.named.any { code.started(it) != null }

    /** Whether [step] only hands on what it is given, to a library that [isFor] that. To change a setting is more than that. */
    private suspend fun tells(step: Step, isFor: LibraryCall.() -> Boolean): Boolean {
        val uses = code.uses(step)
        if (uses.none { it is LibraryUse && it.passesParameter && it.call.isFor() } || !code.isOneWay(step.member)) return false
        return uses.none { use ->
            when (use) {
                is LibraryUse -> use.isStatement && code.libraries.any { it.reach(use.call) != null }
                is OwnUse -> use.isStatement && allTargets(step, use).links.any { it.step.place != step.place && code.reach(it.step.place) != null }
            }
        }
    }

    private suspend fun isUi(place: Place): Boolean {
        if (code.isComposable(place)) return true
        val types = if (place.isClass) code.superTypes(place) else code.signature(place)
        if (types.any { it in STARTED || it in SHOWN } || code.started(place) != null) return true
        // `LazyListScope.books(books)` is no composable, but only draws. A class can take such things and still be about data.
        return !place.isClass && types.any { it == VIEW_MODEL || it.startsWith("androidx.compose.") || it.startsWith("androidx.navigation") }
    }

    private suspend fun isViewModel(place: Place) = place.isClass && VIEW_MODEL in code.superTypes(place)

    private val shared = ConcurrentHashMap<Place, Boolean>()

    /**
     * A class that a ViewModel hands its work to, as in a multiplatform app. It extends nothing that gives it away, so it is
     * known by being where all of the state comes from. A service that several ViewModels read their state from is not one. A
     * repository that only one of them knows can't be told from it, so rule 3 cuts off no path to such a class.
     */
    private suspend fun isShared(place: Place): Boolean = shared[place] ?: run {
        if (!place.isClass || place.isAbstract || !code.showsState(place)) return@run false
        val user = code.within(limit) { code.namedBy(place) }.orEmpty().filter { !it.isAbstract && isViewModel(it) }.singleOrNull()
        user != null && takesAllStateFrom(user, place)
    }.also { shared[place] = it }

    /** Whether a class that isn't about the UI knows it, by itself or by an interface. Then it is a repository or the like. */
    private suspend fun isUsedBelow(place: Place): Boolean = code.within(limit) {
        (listOf(place) + code.parents(place)).any { type ->
            (code.namedBy(type) - code.heirs(type).toSet()).any { it.isClass && !isUi(it) && !isViewModel(it) }
        }
    } == true

    /** Whether rule 7 joins what reads its state to what writes that. */
    private suspend fun keepsState(place: Place): Boolean = part(place) == Part.VIEW_MODEL || isShared(place)

    /** Whether any ViewModel names [place], or an interface that it goes by. */
    suspend fun isAskedByViewModels(place: Place): Boolean = place.isClass && code.within(limit) {
        (listOf(place) + code.parents(place)).any { type ->
            // The first is enough, as some classes are named in hundreds of files.
            channelFlow { code.sitesOfClass(type) { site -> if (site.place.isClass && isViewModel(site.place)) send(site.place) } }.firstOrNull() != null
        }
    } == true

    private suspend fun takesAllStateFrom(viewModel: Place, place: Place): Boolean {
        val shown = code.steps(viewModel).associateWith { code.shown(it.member) }.filterValues { it != Code.Shown.NOT }
        return shown.isNotEmpty() && shown.all { (step, how) ->
            how == Code.Shown.HANDED_ON && code.uses(step).any { use -> use is OwnUse && targets(step, use).links.any { it.step.place == place } }
        }
    }

    private suspend fun rank(step: Step): Int = part(step).ordinal

    private val standIns = ConcurrentHashMap<Place, Reach>()

    suspend fun reach(place: Place): Reach? = standIns[place] ?: code.reach(place)

    // Down

    private val below = ConcurrentHashMap<Step, Links>()
    private val above = ConcurrentHashMap<Step, Links>()

    // Rule 6 goes over the same ground again, once for each function that may fill a table.
    private suspend fun below(step: Step): Links = below[step] ?: findBelow(step).also { below[step] = it }
    private suspend fun above(step: Step): Links = above[step] ?: findAbove(step).also { above[step] = it }

    /** Whether the code of [from] uses [to]. */
    suspend fun isCalledBy(to: Step, from: Step): Boolean {
        fun leadsThere(links: Links) = links.to.any { it.step.place == to.place && it.step.member == to.member }
        below[from]?.let { return leadsThere(it) }
        // To look for one name in a screen takes far less time than to read all that it does.
        return code.uses(from, code.wordsFor(to, from)).any { it is OwnUse } && leadsThere(below(from))
    }

    private suspend fun findBelow(step: Step): Links {
        // Rule 4: the first network or storage class is the end.
        if (part(step) == Part.END) return Links(isEnd = true, reach = setOfNotNull(reach(step.place)))
        if (step !in start && onlyProvides(step)) return Links()
        val found = Below()
        val isComplete = code.within(limit) { findBelow(step, found) } != null
        return Links(
            found.links.distinctBy { it.step to it.isDashed }, found.isEnd || !isComplete, found.reach,
            notes = if (isComplete) emptySet() else setOf(MapNote.MoreUses), unclear = found.unclear,
        )
    }

    /** What has been found so far. */
    private class Below {
        val links = ArrayList<Link>()
        val reach = HashSet<Reach>()
        val unclear = HashMap<Place, List<Step>>()
        var isEnd = false
    }

    private suspend fun findBelow(step: Step, found: Below) {
        val uses = code.uses(step)
        val written = uses.mapNotNullTo(HashSet()) { use -> (use as? OwnUse)?.takeIf { it.isWrite && isStateOf(step.place, it) }?.member }
        for (use in uses) when (use) {
            is LibraryUse -> {
                val itsReach = code.libraries.firstNotNullOfOrNull { it.reach(use.call) }?.takeIf { step.isOwn() }
                if (itsReach != null) found.reach += itsReach
                // Rule 5: a library without a rule may be the end, and the walk goes on from here.
                if (itsReach != null || step.isOwn() && !isPlumbing(use.call)) found.isEnd = true
                // A worker is part of the UI, but this is the one way down to it.
                for (named in use.named) code.started(named)?.let { found.links += Link(it, isDashed = true) }
            }
            is OwnUse -> {
                // Rule 7: whoever writes state doesn't use what others write to it. `state.value = state.value.copy()` reads it too.
                if (use.member in written || !isFollowed(step, use)) continue
                val targets = targets(step, use)
                found.links += targets.links.filter { (it.step.member.hasCode || it.step.member.isAbstract || isKeptState(it.step)) && isBelow(it.step, step) }
                if (targets.usedThrough != null) found.unclear[targets.usedThrough] = implementations(targets.usedThrough, use.member)
            }
        }
        if (isKeptState(step)) found.links += writers(step)
    }

    /**
     * Rule 4: if DI provides a class that leads nowhere, and another class with the same interface is network or storage, the
     * first takes the place of the other. A demo that reads its answers from a file does, and so does a cache in memory.
     */
    private suspend fun standIn(down: MutableMap<Step, Links>) {
        val kept = down.kept()
        for (place in down.keys.filter { it !in kept }.mapTo(LinkedHashSet()) { it.place }) {
            if (!place.isClass || place.isAbstract || part(place) != Part.MIDDLE || kept.any { it.place == place }) continue
            // What others call. The rest is behind that, and nothing behind an end is on the map.
            val called = down.filterKeys { it.place != place }.values.flatMapTo(HashSet()) { links -> links.to.map { it.step } }
            val (outside, inside) = down.keys.filter { it.place == place }.partition { it in called || it in start }
            val reach = code.within(limit) { setOfNotNull(insteadOf(place, outside)) }?.singleOrNull() ?: continue
            // It may lead somewhere from its other functions, and then it only shares an interface.
            if (explore(code.steps(place), ::below).kept().isNotEmpty()) continue
            standIns[place] = reach
            parts[place] = Part.END
            partsOfSteps.keys.removeIf { it.place == place }
            below.keys.removeIf { it.place == place }
            down.keys.removeAll(inside.toSet())
            for (step in outside) down[step] = below(step)
        }
    }

    /** What the class would be that DI could give in place of [place], for one of the functions in [called]. */
    private suspend fun insteadOf(place: Place, called: List<Step>): Reach? {
        for (type in code.parents(place)) {
            if (!type.isAbstract || code.definitions(type).none { place in it.makes }) continue
            val isCalled = code.steps(type).any { step -> (code.member(place, step.member) as? Code.Found.Here)?.member.let { found -> called.any { it.member == found } } }
            if (isCalled) code.heirs(type).filter { !it.isAbstract && it != place }.firstNotNullOfOrNull { code.reach(it) }?.let { return it }
        }
        return null
    }

    /** Rule 10: a box says that it uses an interface with too many implementations, if any of those leads somewhere. */
    private suspend fun noteUnclear(down: MutableMap<Step, Links>) {
        for ((step, links) in down.toMap()) {
            // If that takes too long, they may well do.
            val types = links.unclear.filterValues { implementations -> code.within(limit) { exploreDown(implementations).kept().any { it in implementations } } != false }.keys
            if (types.isNotEmpty()) down[step] = Links(links.to, isEnd = true, links.reach, links.notes + types.map { MapNote.UsedThrough(it.name) }, links.openedBy)
        }
    }

    private suspend fun implementations(type: Place, declared: Member): List<Step> =
        code.heirs(type).filterNot { it.isAbstract }.mapNotNull { heir -> (code.member(heir, declared) as? Code.Found.Here)?.let { Step(heir, it.member) } }

    /** Whether [use] leads down, apart from where it leads to. */
    private suspend fun isFollowed(step: Step, use: OwnUse): Boolean {
        // What is in there belongs to the screen that navigation opens. A map of the app's frame would have every screen in it.
        if (use.opening == Opening.NAVIGATION) return false
        // Rule 11: such a function only runs the block, unless it is there to write the state.
        if (use.hasBlock && !use.member.isComposable) return use.receiver is Receiver.Self && writesState(step.place, use.member)
        return true
    }

    /** To say how an object is made isn't to use it. Or the Application would lead to everything that DI makes, and back. */
    private suspend fun onlyProvides(step: Step) = !isUi(step.place) && code.isDefinition(step.member)

    /** Rule 3. A worker often has the function that enqueues it in its companion object, and that is a way down to it too. */
    private suspend fun isBelow(step: Step, from: Step) =
        rank(step) >= rank(from) || isShared(step.place) || step.place.outer != null && code.started(step.place.outer) != null

    /** Rule 9: a library that only a base class calls says nothing about this screen. */
    private suspend fun Step.isOwn() = member.writtenIn == place || member.writtenIn.name == place.name || part(place) != Part.UI && part(place) != Part.VIEW_MODEL

    // Up

    private suspend fun findAbove(step: Step): Links {
        val found = Above()
        val links = code.within(limit) { findAbove(step, found) }
        if (links != null) return links
        found.notes += MapNote.MoreUses
        return linksTo(found)
    }

    /** What has been found so far. */
    private class Above {
        val links = ConcurrentLinkedQueue<Link>()
        val notes: MutableSet<MapNote> = ConcurrentHashMap.newKeySet()
        val openedBy = ConcurrentLinkedQueue<CodeLink>()
    }

    private suspend fun findAbove(step: Step, found: Above): Links {
        // Rule 4: Android starts these by itself. If what this function does is up to its caller, that one matters too.
        val entry = code.started(step.place)
        if (step.given.isEmpty() && isStarted(step.place) && (entry == null || entry == step)) return Links(isEnd = true, openedBy = if (isScreenClass(step.place)) code.whoOpens(step.place) else emptyList())
        // Rule 4: a worker starts with one function, so the path goes on to that inside the class.
        if (step.given.isEmpty() && entry != null) {
            val inside = search(step, found).to.filter { it.step.place == step.place }
            return Links(inside, isEnd = inside.isEmpty())
        }
        code.destination(step)?.let { return Links(isEnd = true, openedBy = code.whoNames(it)) }
        return search(step, found)
    }

    private suspend fun search(step: Step, found: Above): Links {
        for (used in listOfNotNull(step, code.init(step.place).takeIf { code.handled(step.place) == step })) code.sites(used) { site ->
            for (user in users(site, step)) for (use in code.uses(user, site.words)) {
                if (use !is OwnUse || use.member.name != used.member.name) continue
                check(step, user, use, found.links, found.notes, found.openedBy)
            }
        }
        if (found.openedBy.isEmpty()) found.links += statesWritten(step)
        return linksTo(found)
    }

    private fun linksTo(found: Above): Links {
        // Rule 4: a composable that navigation or an Activity opens is a screen, whoever else calls it.
        if (found.openedBy.isNotEmpty()) return Links(isEnd = true, openedBy = found.openedBy.distinctBy { it.name })
        val sorted = found.links.sortedWith(compareBy({ it.step.place.key }, { it.step.member.key }))
        return Links(sorted.distinctBy { it.step to it.isDashed }, isEnd = found.notes.isNotEmpty(), notes = found.notes)
    }

    /** Adds [user] to what uses [step], if it does. It does if the way down from there leads here, so both ways agree. */
    private suspend fun check(
        step: Step, user: Step, use: OwnUse,
        links: MutableCollection<Link>, notes: MutableCollection<MapNote>, openedBy: MutableCollection<CodeLink>,
    ) {
        if (use.isWrite && isStateOf(user.place, use)) return
        // Rule 7: a function that looks at state to change it, as in `if (!isLoading) isLoading = true`, shows it to nobody.
        if (isKeptState(step) && writers(step).any { it.step == user && it.via.isEmpty() }) return
        val given = given(step, use)
        val from = user.copy(given = given)
        val targets = targets(from, use)
        val link = targets.links.firstOrNull { step.covers(it.step) || it.step.isInheritedFrom(step) }
        val unknown = step.given.keys.firstNotNullOfOrNull { index -> use.arguments[index]?.takeIf { link != null && index !in link.step.given } }
        if (unknown != null) {
            // The call above is reached, and it doesn't show which class it passes either.
            unknown.type()?.let { notes += MapNote.UsedThrough(it.name) }
        } else if (link != null && (user in start || !onlyProvides(user))) {
            if (use.opening != null && step.member.isComposable) code.link(user)?.let { openedBy += it }
            // The block that navigation shows belongs to the screen in it, and not to the function with every screen of the app.
            for (reader in use.screens.ifEmpty { listOf(from) }) if (rank(reader) <= rank(step) || isShared(step.place)) links += Link(reader, link.through, via = link.via)
        } else if (targets.usedThrough != null && (code.member(step.place, use.member) as? Code.Found.Here)?.member == step.member) {
            // Rule 10: nothing shows whether this class is meant.
            if (targets.usedThrough in code.parents(step.place)) notes += MapNote.UsedThrough(targets.usedThrough.name)
        }
    }

    /** Only for a start in a class that others extend, as every other step has the class that an object really is of. */
    private suspend fun Step.isInheritedFrom(step: Step) =
        (step.place.isAbstract || step in start) && member == step.member && step.place in code.parents(place)

    /** What the parameters of the user must be for [use] to lead to [step]. Its own callers then have to show that. */
    private fun given(step: Step, use: OwnUse): Map<Int, Place> {
        val given = HashMap<Int, Place>()
        (use.receiver as? Receiver.Parameter)?.takeIf { it.type.isAbstract && it.type != step.place }?.let { given[it.index] = step.place }
        for ((index, type) in step.given) (use.arguments[index] as? Receiver.Parameter)?.takeIf { it.type != type }?.let { given[it.index] = type }
        return given
    }

    /** The classes that may have the code of [site]: its own, and rule 9, those below it that name what [step] is about. */
    private suspend fun users(site: Site, step: Step): List<Step> {
        if (!site.place.isClass) return listOf(Step(site.place, site.member))
        val users = LinkedHashSet<Place>()
        if (!site.place.isAbstract) users += site.place
        if (step.place != site.place && site.place in code.parents(step.place)) users += step.place
        users += code.heirs(site.place).filter { !it.isAbstract && names(it, step.place) }
        // The user asked about the base class itself, or nobody below it knows of this.
        if (site.place == step.place || users.isEmpty() && part(site.place) != Part.VIEW_MODEL) users += site.place
        return users.map { Step(it, site.member) }
    }

    // Rule 4

    private suspend fun isStarted(place: Place): Boolean = if (place.outer != null) isStarted(place.outer) else place.isClass && (code.superTypes(place).any { it in STARTED } || code.started(place) != null)
    private suspend fun isScreenClass(place: Place) = code.superTypes(place).any { it in SCREENS }

    // Rule 7: whatever reads the state of a ViewModel is joined to whatever writes it.

    private suspend fun isStateOf(place: Place, use: OwnUse): Boolean =
        use.receiver is Receiver.Self && keepsState(place) && code.isState(use.member)

    private suspend fun isKeptState(step: Step): Boolean = keepsState(step.place) && code.isState(step.member)

    /** What [step], a function of a ViewModel, writes. */
    private suspend fun statesWritten(step: Step): List<Link> {
        if (!keepsState(step.place)) return emptyList()
        return code.steps(step.place).filter { code.isState(it.member) }.flatMap { state ->
            writers(state).filter { it.step == step }.map { Link(state, via = it.via) }
        }
    }

    private suspend fun writesState(place: Place, member: Member): Boolean =
        keepsState(place) && code.uses(Step(place, member)).any { it is OwnUse && it.isWrite && isStateOf(place, it) }

    private val writers = ConcurrentHashMap<Step, List<Link>>()

    /**
     * What writes [state]. If a function only writes what it is given, as `show(books)` and `setState { }` do, it is also
     * whoever calls that.
     */
    private suspend fun writers(state: Step): List<Link> = writers[state] ?: run {
        val found = LinkedHashMap<Step, Link>()
        val open = ArrayDeque(listOf(Link(state)))
        while (open.isNotEmpty()) {
            val next = open.removeFirst()
            for (step in code.steps(state.place)) {
                if (step == next.step || step in found) continue
                val writes = code.uses(step, setOfNotNull(next.step.member.name)).filterIsInstance<OwnUse>().filter { use ->
                    use.receiver is Receiver.Self && (use.isWrite || next.step != state) && targets(step, use).links.any { it.step == next.step }
                }
                if (writes.isEmpty()) continue
                val link = Link(step, via = if (next.step == state) emptyList() else next.via + next.step)
                found[step] = link
                if (writes.any { it.passesParameter }) open += link
            }
        }
        found.values.toList()
    }.also { writers[state] = it }

    /** If no path from a ViewModel leads to a screen, the screens that get it are joined to it. */
    private suspend fun joinScreens(up: MutableMap<Step, Links>) {
        val kept = up.kept()
        val lost = up.keys.filter { it !in kept && part(it.place) == Part.VIEW_MODEL && !it.place.isAbstract }.groupBy { it.place }
        for ((viewModel, steps) in lost) {
            if (kept.any { it.place == viewModel }) continue
            val holders = ConcurrentHashMap.newKeySet<Step>()
            val isComplete = code.within(limit) {
                code.sitesOfClass(viewModel) { site ->
                    val step = Step(site.place, site.member)
                    // The property that holds it is no part of the path.
                    if (part(site.place) == Part.UI && viewModel in code.holds(step)) holders += code.steps(site.place).firstOrNull { it.member.isInit } ?: step
                }
            } != null
            val screens = holders.sortedBy { it.member.key }
            for (step in steps) up[step] = up.getValue(step).with(screens.map { Link(it, isDashed = true) }, isComplete)
            exploreInto(up, screens, ::above)
        }
    }

    /** The same from the other side: a screen that gets a ViewModel, but uses nothing of it that leads anywhere. */
    private suspend fun joinViewModels(down: MutableMap<Step, Links>) {
        val screens = down.keys.filter { step -> part(step.place) == Part.UI && code.uses(step).none { it is OwnUse && it.opening == Opening.NAVIGATION } }
        for (screen in screens) for (viewModel in code.holds(screen)) {
            if (part(viewModel) != Part.VIEW_MODEL || viewModel.isAbstract || down.kept().any { it.place == viewModel }) continue
            val steps = code.steps(viewModel)
            down[screen] = down.getValue(screen).with(steps.map { Link(it, isDashed = true) })
            exploreInto(down, steps, ::below)
            standIn(down)
        }
    }

    // Rules 9 and 10: which class a call leads to

    private class Targets(val links: List<Link>, val usedThrough: Place? = null)

    /** Without whatever [handsOver], unless the user asked for just that. */
    private suspend fun targets(from: Step, use: OwnUse): Targets = allTargets(from, use).let { all ->
        Targets(all.links.filter { link -> val place = link.step.place; place == from.place || start.any { it.place == place } || !handsOver(place) }, all.usedThrough)
    }

    private suspend fun allTargets(from: Step, use: OwnUse): Targets {
        val declared = use.member
        // Without a class there is nothing to choose, except between platforms.
        if (!declared.writtenIn.isClass) {
            val members = code.actuals(declared).ifEmpty { listOf(declared) }
            return Targets(members.flatMap { withArguments(Step(it.writtenIn, it), from, use) }.filter { isNamedBy(from, it.place, null) }.map { Link(it) })
        }
        val receiver = use.receiver
        val through = when (receiver) {
            null -> declared.writtenIn
            Receiver.Self -> from.place.takeIf { it == declared.writtenIn || declared.writtenIn in code.parents(it) } ?: declared.writtenIn
            Receiver.Super -> return Targets(listOf(Link(Step(from.place, declared))))
            is Receiver.Parameter -> from.given[receiver.index] ?: receiver.type
            is Receiver.Of -> receiver.type
        }
        val isSelf = receiver == Receiver.Self && through == from.place && !(through.isAbstract && declared.isAbstract)
        val classes = if (isSelf) listOf(through) else classesBehind(through, from.place, receiver?.asked ?: Asked()) ?: return Targets(emptyList(), through)
        val named = (receiver as? Receiver.Parameter)?.type ?: through
        val steps = classes.flatMap { find(it, declared) } + if (declared.isInit) classes.mapNotNull { code.handled(it) } else emptyList()
        return Targets(steps.filter { isNamedBy(from, it.place, through) }.flatMap { withArguments(it, from, use) }.map { Link(it, named) })
    }

    /** What [place] has for [declared]. If it hands that on to an object it wraps, what that one has. */
    private suspend fun find(place: Place, declared: Member, seen: Set<Place> = emptySet()): List<Step> = when (val found = code.member(place, declared)) {
        // The entries of an enum can each have their own version of a function, and they share its box.
        is Code.Found.Here -> if (!found.member.isAbstract) listOf(Step(place, found.member))
        else code.steps(place).filter { it.member.name == declared.name && !it.member.isAbstract }.ifEmpty { listOf(Step(place, found.member)) }
        // Two wrappers can each get the other, as far as anyone can tell.
        is Code.Found.Delegated -> classesBehind(found.to, place, found.asked).orEmpty().filter { it != place && it !in seen }.flatMap { find(it, declared, seen + place) }
        Code.Found.Nowhere -> emptyList()
    }

    /**
     * Rule 9: what a class inherits only counts where it leads to something that the class declares or names itself. Every
     * screen would get the chores of its base class otherwise.
     */
    private suspend fun isNamedBy(from: Step, target: Place, through: Place?): Boolean {
        if (from.member.writtenIn == from.place || !from.place.isClass || from.member.writtenIn.name == from.place.name) return true
        return target == from.place || target in from.given.values || names(from.place, target) || through != null && code.names(from.place, through)
    }

    /** Whether the code of [place] names [target], by itself or by an interface. */
    private suspend fun names(place: Place, target: Place) = (listOf(target) + code.parents(target)).any { code.names(place, it) }

    /**
     * One step for each class that an argument can be, if the function takes an interface. A screen can take ten states of
     * three kinds each. Rather than every combination, the function then finds out for itself what those can be.
     */
    private suspend fun withArguments(step: Step, from: Step, use: OwnUse): List<Step> {
        val given = LinkedHashMap<Int, List<Place>>()
        for ((index, argument) in use.arguments) {
            given[index] = when (argument) {
                Receiver.Self -> listOf(from.place)
                Receiver.Super -> continue
                is Receiver.Parameter -> from.given[argument.index]?.let(::listOf) ?: continue
                is Receiver.Of -> classesBehind(argument.type, from.place, argument.asked) ?: continue
            }
        }
        var steps = listOf(step)
        for ((index, classes) in given.entries.sortedBy { it.value.size }) {
            if (classes.size > 1 && steps.size * classes.size > COMBINED) break
            steps = steps.flatMap { each -> classes.map { each.copy(given = each.given + (index to it)) } }
        }
        return steps
    }

    /**
     * Rule 10: the classes that an object of [type] can be, for whoever is in [from] and has [asked] for it. Without that, it
     * can be any of them. Null if there are too many to follow all of them.
     */
    private suspend fun classesBehind(type: Place, from: Place, asked: Asked?, seen: Set<Place> = emptySet()): List<Place>? {
        if (!type.isAbstract && !type.isOpen) return listOf(type)
        val definitions = code.definitions(type).filterNot { it.passesOn }
        if (!type.isAbstract) {
            // It is what it says, unless DI gives a class below it instead.
            val given = if (asked == null) definitions else meant(definitions, type, from, asked)
            return given.flatMap { it.makes }.distinct().ifEmpty { listOf(type) }.takeIf { it.size <= FOLLOWED }
        }
        // A library makes the object, as Room and Retrofit do.
        val isMadeByLibrary = code.reach(type) != null && definitions.all { it.makes.isEmpty() } && (definitions.isNotEmpty() || code.heirs(type).isEmpty())
        if (isMadeByLibrary) return listOf(type)
        val meant = if (asked == null) definitions else meant(definitions, type, from, asked)
        val provided = meant.flatMap { it.makes }.distinct()
        val inner = meant.flatMap { it.wraps }.distinct()
        val all = (provided + inner).ifEmpty { heirs(type, asked) }.flatMap { if (it.isAbstract && it != type && it !in seen) classesBehind(it, from, Asked(), seen + type).orEmpty() else listOf(it) }.distinct()
        if (all.isEmpty()) return listOf(type)
        val classes = when {
            from in all -> {
                // Only the wrapper gets to the inner one, which is what its own definition puts into it.
                val next = definitions.filter { from in it.makes || from in it.wraps }
                    .flatMap { definition -> definition.wraps.dropWhile { from in definition.wraps && it != from }.minus(from).take(1) }
                next.ifEmpty { all - from }.ifEmpty { heirs(type, asked) - from }
            }
            // Without a definition, nobody knows whether the wrapper is in use.
            provided.isEmpty() -> all
            else -> all.filter { it !in inner }
        }
        return classes.takeIf { it.size <= FOLLOWED }
    }

    /** The definitions that DI goes by for whoever has [asked] like that. All that it could be, if none is quite the same. */
    private suspend fun meant(definitions: List<Definition>, type: Place, from: Place, asked: Asked): List<Definition> {
        val fitting = definitions.thatFit(type, asked) { it.arguments[type].orEmpty() }
        val asMany = fitting.filter { it.isOneOfMany == asked.isOneOfMany }.ifEmpty { fitting }
        if (asMany.all { it.qualifiers.isEmpty() }) return asMany
        val qualifiers = qualifiers(from, asked) ?: return asMany
        // An ordinary class can be what it says, if DI only has others under a qualifier.
        return asMany.filter { it.qualifiers in qualifiers }.ifEmpty { if (type.isAbstract) asMany else emptyList() }
    }

    /** The qualifiers that DI goes by for whoever has [asked] like that. Null if somebody passes the object on by hand. */
    private suspend fun qualifiers(from: Place, asked: Asked): Set<Set<String>>? {
        if (asked.qualifiers.isNotEmpty() || asked.isInjected) return setOf(asked.qualifiers)
        val keeper = asked.keptBy ?: return null
        val name = asked.name ?: return null
        if (keeper != from && keeper in code.parents(from)) return code.passedUp(from, keeper, name)?.let { qualifiers(from, it) }
        // With Koin, the class itself has nothing to say about that, but only the definition that makes it.
        val byDi = code.definitions(keeper).filter { it.isMaker && keeper in it.makes }
        return byDi.mapTo(HashSet()) { it.asks[keeper to name].orEmpty() }.takeIf { it.isNotEmpty() }
    }

    /** The implementations of [type]. For a `Repository<Book>`, not that of a `Repository<Author>`. */
    private suspend fun heirs(type: Place, asked: Asked?): List<Place> =
        code.heirs(type).filterNot { it.isAbstract }.let { heirs -> if (asked == null) heirs else heirs.thatFit(type, asked) { code.argumentsOf(it, type) } }

    private suspend fun <T> List<T>.thatFit(type: Place, asked: Asked, arguments: suspend (T) -> List<String?>): List<T> {
        if (asked.arguments.all { it == null }) return this
        val fitting = filter { each -> asked.arguments.zip(arguments(each)).all { (wanted, given) -> wanted == null || given == null || wanted == given } }
        return if (fitting.isEmpty() && code.isVariant(type)) this else fitting
    }

    // Rule 8

    /** From a composable that only takes its state, goes on where that is set, and down from there. */
    private suspend fun followArguments(start: Step, drawing: Drawing) {
        if (!start.member.isComposable && (start.place.isClass || part(start.place) != Part.UI)) return
        followArguments(start, null, drawing, HashSet())
    }

    private suspend fun followArguments(composable: Step, parameters: Set<Int>?, drawing: Drawing, seen: MutableSet<Pair<Step, Set<Int>?>>): Boolean {
        if (!seen.add(composable to parameters)) return false
        var isFound = false
        val calls = ConcurrentLinkedQueue<Code.Call>()
        if (code.within(limit) { code.arguments(composable, parameters, calls) } == null) drawing.notes.getOrPut(composable.place, ::HashSet) += MapNote.MoreUses
        for (call in calls) {
            val links = call.uses.filterIsInstance<OwnUse>().flatMap { use ->
                targets(call.from, use).links.filter { part(it.step) != Part.UI }.map { link -> Triple(use.screens.filter { it.member == composable.member }.ifEmpty { listOf(call.from) }, link, use) }
            }
            val down = exploreDown(links.map { it.second.step })
            val kept = down.kept()
            val leading = links.filter { it.second.step in kept }
            addKept(drawing, down, isUp = false, kept)
            for ((readers, link) in leading) for (reader in readers) {
                drawing.add(reader, link.step, isDashed = false)
                if (link.through != null && link.through != link.step.place) drawing.interfaces.getOrPut(link.step.place, ::LinkedHashSet) += link.through
                if (reader != composable) drawing.add(reader, composable, isDashed = false)
            }
            val isPassedOn = call.passes.isNotEmpty() && followArguments(call.from, call.passes, drawing, seen)
            if (isPassedOn) drawing.add(call.from, composable, isDashed = false)
            isFound = isFound || leading.isNotEmpty() || isPassedOn
        }
        return isFound
    }

    // Rule 6

    /**
     * If the map has a table on it but not the network, adds whatever fills that table. From there it goes up to the worker
     * and down to the network, and both ways to what is on the map already, because leaving out that link would be odd.
     */
    private suspend fun fillTables(drawing: Drawing) {
        val ends = drawing.steps.filter { part(it) == Part.END }
        val reached = ends.mapNotNullTo(HashSet()) { reach(it.place) } + drawing.reach.values.flatten()
        if (Reach.NETWORK in reached) return
        val shown = drawing.steps.mapTo(HashSet()) { it.place.name }
        val fillers = ends.filter { code.reach(it.place) == Reach.STORAGE }.flatMap { code.fillers(it) }.distinct()
        for (filler in fillers) {
            val up = explore(listOf(filler)) { step ->
                if (step != filler && (usesNetwork(step).isNotEmpty() || isWorker(step.place))) Links(isEnd = true) else solid(above(step))
            }
            addKept(drawing, up, isUp = true)
            for (source in up.filter { it.value.isEnd && it.key != filler }.keys) {
                val down = exploreDown(listOf(source))
                addKept(drawing, down, isUp = false, down.kept { _, links -> Reach.NETWORK in links.reach })
                val known = down.filterKeys { it.place.name in shown || it.place == source.place }
                addKept(drawing, known, isUp = false, known.kept { step, links -> links.isEnd && partsOfSteps[step] == Part.END })
                val callers = explore(listOf(source)) { step ->
                    if (step.place.name in shown && step.place != source.place) Links(isEnd = true)
                    else solid(above(step)).let { Links(it.to, isEnd = it.isEnd && isWorker(step.place)) }
                }
                addKept(drawing, callers, isUp = true)
            }
        }
    }

    private fun solid(links: Links) = Links(links.to.filter { !it.isDashed }, links.isEnd)

    private suspend fun isWorker(place: Place) = code.started(place) != null

    /** The way from [step] to the network. Empty if there is none. */
    private suspend fun usesNetwork(step: Step): Map<Step, Links> =
        exploreDown(listOf(step)).takeIf { found -> found.values.any { Reach.NETWORK in it.reach } }.orEmpty()

    // Rule 5

    /** Nothing leads to an end, so this is only to show what is around the start. */
    private suspend fun showNeighbours(start: Set<Step>, drawing: Drawing) {
        drawing.leadsNowhere = true
        for (step in start) {
            for (link in below(step).to) drawing.add(step, link.step, link.isDashed)
            // For the function with the navigation in it, those are its screens.
            for (use in code.uses(step)) if (use is OwnUse && use.opening == Opening.NAVIGATION && use.member.isComposable) {
                for (link in targets(step, use).links) drawing.add(step, link.step, isDashed = false)
            }
            for (link in above(step).to) drawing.add(link.step, step, link.isDashed)
        }
    }

    // The start

    /** What an interface stands for: the class that callers get, and what that one wraps. */
    suspend fun startsFor(type: Place): List<Place> {
        val found = LinkedHashSet<Place>()
        val open = ArrayDeque(code.within(limit) { classesBehind(type, type, asked = null).orEmpty() }.orEmpty().ifEmpty { listOf(type) })
        while (open.isNotEmpty()) {
            val next = open.removeFirst()
            if (found.add(next) && next != type && code.wraps(next, type)) open += classesBehind(type, next, asked = null).orEmpty()
        }
        return found.toList()
    }

    /** What callers of [declared], a function without a body, get to. */
    suspend fun startsFor(declared: Member): List<Step> =
        code.within(limit) { classesBehind(declared.writtenIn, declared.writtenIn, asked = null).orEmpty() }.orEmpty().flatMap { find(it, declared) }.distinct().ifEmpty { listOf(Step(declared.writtenIn, declared)) }

    companion object {
        /** Rule 10: with more implementations than this, the code has to show which one is meant. */
        private const val FOLLOWED = 3

        /** Enough for two arguments that can each be of so many classes. */
        private const val COMBINED = FOLLOWED * FOLLOWED

        private const val VIEW_MODEL = "androidx.lifecycle.ViewModel"
        private val SCREENS = setOf("android.app.Activity", "android.app.Fragment", "androidx.fragment.app.Fragment")

        /** What Android starts by itself. A home screen widget is a receiver. */
        private val STARTED = SCREENS + setOf(
            "android.app.Application", "android.app.Service", "android.content.BroadcastReceiver", "android.content.ContentProvider", "androidx.glance.appwidget.GlanceAppWidget",
        )

        /** The rest of the UI. Nothing starts it, so a path goes on from there. */
        private val SHOWN = setOf(
            "android.view.View", "android.app.Dialog", "androidx.recyclerview.widget.RecyclerView.Adapter", "androidx.recyclerview.widget.RecyclerView.ViewHolder",
        )
    }
}
