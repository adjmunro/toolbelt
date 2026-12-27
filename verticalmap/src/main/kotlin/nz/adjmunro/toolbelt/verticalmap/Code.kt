package nz.adjmunro.toolbelt.verticalmap

import com.intellij.openapi.application.ReadConstraint
import com.intellij.openapi.application.constrainedReadAction
import com.intellij.openapi.diagnostic.ControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.GeneratedSourcesFilter
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.TestSourcesFilter
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.impl.cache.CacheManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.UsageSearchContext
import com.intellij.util.text.StringSearcher
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import nz.adjmunro.toolbelt.gradlemodel.moduleDependencies
import nz.adjmunro.toolbelt.verticalmap.library.LibraryRule
import nz.adjmunro.toolbelt.verticalmap.library.classes
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.components.resolveToCall
import org.jetbrains.kotlin.analysis.api.expressions.expressionType
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.scopes.memberScope
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.symbols.allOverriddenSymbols
import org.jetbrains.kotlin.analysis.api.symbols.classSymbol
import org.jetbrains.kotlin.analysis.api.symbols.isSubClassOf
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.analysis.api.symbols.typeParameters
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.allSupertypes
import org.jetbrains.kotlin.analysis.api.types.defaultType
import org.jetbrains.kotlin.analysis.api.types.isUnitType
import org.jetbrains.kotlin.analysis.api.types.type
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.base.facet.platform.platform
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.idea.stubindex.KotlinFullClassNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinSuperClassIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelFunctionFqnNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelPropertyFqnNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTypeAliasByExpansionShortNameIndex
import org.jetbrains.kotlin.kdoc.psi.api.KDoc
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.platform.has
import org.jetbrains.kotlin.platform.isCommon
import org.jetbrains.kotlin.platform.jvm.JvmPlatform
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtBlockExpression
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassLiteralExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDelegatedSuperTypeEntry
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtOperationReferenceExpression
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.KtValueArgumentName
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType
import org.jetbrains.kotlin.psi.psiUtil.isAncestor
import org.jetbrains.kotlin.psi.psiUtil.parents
import org.jetbrains.kotlin.psi.psiUtil.parentsWithSelf
import org.jetbrains.kotlin.types.Variance

/**
 * Answers what the walk asks about the code, and remembers it for as long as one map takes. It knows no rules, only what
 * is there. Each answer takes a read action or a few, all of them short, so that typing never has to wait and a keystroke
 * costs little work. It also leaves out what rule 11 calls no part of the app: tests, previews and generated code.
 */
internal class Code(
    private val project: Project,
    /** Runs what several paths may ask for at once. One of them giving up doesn't stop it for the others. */
    private val scope: CoroutineScope,
    val libraries: List<LibraryRule>,
    private val onRead: () -> Unit = {},
) {
    private val answers = ConcurrentHashMap<Any, Deferred<Any?>>()

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T> remember(question: String, about: Any?, answer: suspend () -> T): T =
        answers.computeIfAbsent(question to about) { scope.async(start = CoroutineStart.LAZY) { answer() } }.await() as T

    suspend fun <T> read(action: () -> T): T {
        onRead()
        return constrainedReadAction(ReadConstraint.inSmartMode(project), ReadConstraint.withDocumentsCommitted(project)) { action() }
    }

    /** Null if [work] isn't done within [limit], not counting the time that the IDE spends on indexing. It is cancelled then. */
    suspend fun <T : Any> within(limit: Duration?, work: suspend () -> T): T? {
        if (limit == null) return work()
        if (limit <= Duration.ZERO) return null
        return coroutineScope {
            val result = async { work() }
            var left: Duration = limit
            while (left > Duration.ZERO && !result.isCompleted) {
                val part = minOf(left, 50.milliseconds)
                withTimeoutOrNull(part) { result.join() }
                if (!DumbService.isDumb(project)) left -= part
            }
            if (result.isCompleted) result.await() else null.also { result.cancel() }
        }
    }

    // What is part of the app

    private val index = ProjectFileIndex.getInstance(project)
    private val ours = ConcurrentHashMap<VirtualFile, Boolean>()
    @Volatile
    private var testFolders: Set<VirtualFile> = emptySet()
    @Volatile
    private var otherFolders: Set<VirtualFile> = emptySet()

    /** Fakes can be in the main source set of a module that only the tests of others use. Call it first. */
    suspend fun findTestModules() = read {
        val dependencies = moduleDependencies(project).all
        val forTests = HashSet<VirtualFile>()
        do {
            val found = dependencies.groupBy { it.to.directory }.filter { (module, users) ->
                // An app has no users at all, and what the sync alone knows can be the module that measures the app.
                module !in forTests && users.any { it.isDeclared } && users.all { it.isForTests || it.from.directory in forTests }
            }.keys
            forTests += found
        } while (found.isNotEmpty())
        testFolders = forTests
        otherFolders = dependencies.flatMapTo(HashSet()) { listOf(it.from.directory, it.to.directory) } - forTests
    }

    private fun isOurs(element: PsiElement): Boolean = element.containingFile?.originalFile?.virtualFile?.let(::isOurs) == true

    private fun isOurs(file: VirtualFile): Boolean = ours.getOrPut(file) {
        file.extension == "kt" && index.isInSourceContent(file) && !TestSourcesFilter.isTestSources(file, project) &&
            // The filters know what Hilt and Room write, but not what protobuf does.
            !GeneratedSourcesFilter.isGeneratedSourceByAnyFilter(file, project) && "/build/generated/" !in file.path &&
            (testFolders.isEmpty() || generateSequence(file.parent) { it.parent }.firstOrNull { it in testFolders || it in otherFolders } !in testFolders)
    }

    private val searchScope: GlobalSearchScope =
        GlobalSearchScope.getScopeRestrictedByFileTypes(GlobalSearchScope.projectScope(project), KotlinFileType.INSTANCE)

    private fun KtDeclaration.isPreview(): Boolean = this is KtNamedFunction && annotationEntries.any { entry ->
        val name = entry.shortName?.asString().orEmpty()
        name.startsWith("Preview") || name.endsWith("Preview") || name.endsWith("Previews")
    }

    // Classes

    /** The qualified names of every class above it, libraries included. */
    suspend fun superTypes(place: Place): Set<String> = remember("superTypes", place) {
        ask(place.code, emptySet()) { declaration ->
            val type = (declaration as? KtClassOrObject)?.namedSymbol()?.defaultType ?: return@ask emptySet()
            type.allSupertypes.mapNotNullTo(LinkedHashSet()) { it.className() }
        }
    }

    /** What a function outside any class extends and takes. */
    suspend fun signature(place: Place): Set<String> = remember("signature", place) {
        ask(place.code, emptySet()) { declaration ->
            val symbol = declaration.symbol as? KaCallableSymbol ?: return@ask emptySet()
            val types = listOfNotNull(symbol.receiverParameter?.returnType) + (symbol as? KaFunctionSymbol)?.valueParameters.orEmpty().map { it.returnType }
            types.flatMapTo(HashSet()) { type -> (sequenceOf(type) + type.allSupertypes).mapNotNull { it.className() } }
        }
    }

    /** A composable, or a class that has some, as a screen of its own often does. */
    suspend fun isComposable(place: Place): Boolean = remember("isComposable", place) {
        read {
            val declaration = place.code.element
            if (declaration is KtClassOrObject) declaration.declarations.any { it.isComposable() } else declaration?.isComposable() == true
        }
    }

    /** What code can call the class: its own name, and those of its type aliases. */
    private suspend fun namesOf(place: Place): Set<String> = remember("namesOf", place) {
        val names = linkedSetOf(place.shortName)
        val open = ArrayDeque(names)
        while (open.isNotEmpty()) {
            val name = open.removeFirst()
            val aliases = read { KotlinTypeAliasByExpansionShortNameIndex.Helper[name, project, searchScope].filter { isOurs(it) }.map { it.pointer() } }
            for (alias in aliases) {
                val another = ask(alias, null) { it.name.takeIf { _ -> it.getTypeReference()?.type?.sourceClass()?.toPlace() == place } }
                if (another != null && names.add(another)) open += another
            }
        }
        names
    }

    context(_: KaSession)
    private fun KtClassOrObject.namedSymbol(): KaNamedClassSymbol? = classSymbol as? KaNamedClassSymbol

    /** The project's own classes above it, the nearest first. */
    suspend fun parents(place: Place): List<Place> = remember("parents", place) {
        ask(place.code, emptyList()) { declaration ->
            val type = (declaration as? KtClassOrObject)?.namedSymbol()?.defaultType ?: return@ask emptyList()
            type.allSupertypes.mapNotNull { it.sourceClass()?.takeIf(::isOurs)?.toPlace() }.toList()
        }
    }

    /** What [place] fills in for the type parameters of the classes above it. */
    private suspend fun typeArguments(place: Place): Map<Pair<Place, String>, TypeArgument> = remember("typeArguments", place) {
        ask(place.code, emptyMap()) { declaration ->
            val type = (declaration as? KtClassOrObject)?.namedSymbol()?.defaultType ?: return@ask emptyMap()
            val found = HashMap<Pair<Place, String>, TypeArgument>()
            for (parent in type.allSupertypes.filterIsInstance<KaClassType>()) {
                val symbol = parent.symbol as? KaNamedClassSymbol ?: continue
                val source = symbol.source?.toPlace() ?: continue
                symbol.typeParameters.zip(parent.typeArguments).forEach { (parameter, argument) ->
                    argument.type?.let { found[source to parameter.name.asString()] = TypeArgument(it.sourceClass()?.toPlace(), it.fullName()) }
                }
            }
            found
        }
    }

    /** What [place] has between the angle brackets of [type], a class above it. Null for what it leaves open. */
    suspend fun argumentsOf(place: Place, type: Place): List<String?> = remember("argumentsOf", place) {
        ask(place.code, emptyMap()) { declaration ->
            val own = (declaration as? KtClassOrObject)?.namedSymbol()?.defaultType ?: return@ask emptyMap()
            own.allSupertypes.mapNotNull { parent -> parent.sourceClass()?.let { it.toPlace() to parent.argumentNames() } }.toMap()
        }
    }[type].orEmpty()

    /** What [place] passes to [keeper], a class above it, for its constructor parameter [name]. Null if that isn't plain to see. */
    suspend fun passedUp(place: Place, keeper: Place, name: String): Asked? = remember("passedUp", Triple(place, keeper, name)) {
        val parents = parents(place)
        // `parents` has the nearest first, and each of those may only pass on what it gets itself.
        val direct = parents.firstOrNull { it == keeper || keeper in parents(it) } ?: return@remember null
        val wanted = if (direct == keeper) name else passedUp(direct, keeper, name)?.takeIf { it.keptBy == direct && it.qualifiers.isEmpty() }?.name ?: return@remember null
        ask(place.code, null) { declaration -> (direct.code.element as? KtClassOrObject)?.let { BodyReader(declaration, libraries, ::isOurs).passedUp(it, wanted) } }
    }

    /** Whether it has an `out` or an `in`, so that a `Source<Book>` can be a `Source<Any>` as well. */
    suspend fun isVariant(place: Place): Boolean = remember("isVariant", place) {
        read { (place.code.element as? KtClass)?.typeParameters.orEmpty().any { it.variance != Variance.INVARIANT } }
    }

    /** Every class below it, also through others. */
    suspend fun heirs(place: Place): List<Place> = remember("heirs", place) {
        val found = LinkedHashSet<Place>()
        val open = ArrayDeque(listOf(place))
        while (open.isNotEmpty()) {
            val parent = open.removeFirst()
            val names = namesOf(parent)
            val children = read { names.flatMap { KotlinSuperClassIndex.Helper[it, project, searchScope] }.distinct().filter { it !is KtEnumEntry && isOurs(it) }.map { it.pointer() } }
            for (child in children) {
                val heir = ask(child, null) { declaration ->
                    declaration.takeIf { it.superTypeListEntries.any { entry -> entry.typeReference?.type?.sourceClass()?.toPlace() == parent } }?.toPlace()
                }
                if (heir != null && heir != place && found.add(heir)) open += heir
            }
        }
        // For an `expect` class, the classes of the same name on each platform.
        found += read {
            if (place.code.element?.hasModifier(KtTokens.EXPECT_KEYWORD) != true) return@read emptyList()
            KotlinFullClassNameIndex.Helper[place.name, project, searchScope].filter { it.hasModifier(KtTokens.ACTUAL_KEYWORD) && isOurs(it) }.map { it.toPlace() }
        }
        found.sortedBy { it.key }
    }

    /** Whether the code of the class, without what it inherits, has the name of [type] in it. */
    suspend fun names(place: Place, type: Place): Boolean {
        val names = remember("names", place) {
            read { place.code.element?.collectDescendantsOfType<KtSimpleNameExpression>()?.mapTo(HashSet()) { it.getReferencedName() }.orEmpty() }
        }
        return names.isNotEmpty() && namesOf(type).any { it in names }
    }

    /** Whether its constructor takes an object of [type], as that of a wrapper does. */
    suspend fun wraps(place: Place, type: Place): Boolean = remember("wraps", place to type) {
        ask(place.code, false) { declaration ->
            val constructor = (declaration as? KtClassOrObject)?.primaryConstructorParameters.orEmpty()
            constructor.any { it.typeReference?.type?.sourceClass()?.toPlace() == type }
        }
    }

    /** Network or storage, if the class is annotated for it or calls such a library. A key-value store only if there is nothing else. */
    suspend fun reach(place: Place): Reach? = remember("reach", place) {
        val annotated = read { (place.code.element as? KtClassOrObject)?.let { declaration -> libraries.firstNotNullOfOrNull { it.reach(declaration) } } }
        if (annotated != null) return@remember annotated
        var settings: Reach? = null
        // What a data source inherits counts too, or a shared `get()` in its base class would hide the network.
        for (part in if (place.isClass) listOf(place) + parents(place).filterNot { it.isInterface() } else listOf(place)) {
            if (!read { part.code.element?.containingKtFile?.mentionsNetworkOrStorage() == true }) continue
            for (step in ownSteps(part)) for (use in uses(step)) {
                val reach = (use as? LibraryUse)?.let { libraries.firstNotNullOfOrNull { library -> library.reach(it.call) } } ?: continue
                if (reach != Reach.SETTINGS) return@remember reach
                settings = reach
            }
        }
        settings
    }

    private suspend fun Place.isInterface() = read { (code.element as? KtClass)?.isInterface() == true }

    private fun KtFile.mentionsNetworkOrStorage(): Boolean = mentions(libraries.flatMap { library -> library.packages.map { "$it." } })

    /** By its text, as nobody has to import what they write out in full. */
    private fun KtFile.mentions(words: List<String>): Boolean = viewProvider.contents.toString().let { text -> words.any { it in text } }

    /** Whether a file with code of the class has one of [words] in it. */
    suspend fun mentions(place: Place, words: List<String>): Boolean = remember("mentions", place to words) {
        (listOf(place) + parents(place)).mapNotNull { it.code.virtualFile }.distinct().any { fileMentions(it, words) }
    }

    private suspend fun fileMentions(file: VirtualFile, words: List<String>): Boolean = remember("fileMentions", file to words) {
        read { ktFile(file)?.mentions(words) == true }
    }

    /** The function of a worker that the library runs. */
    suspend fun started(place: Place): Step? {
        val name = superTypes(place).firstNotNullOfOrNull { type -> libraries.firstNotNullOfOrNull { it.started(type) } } ?: return null
        return steps(place).firstOrNull { it.member.name == name }
    }

    /** The function of the class that a library runs on each object of it that it gets. */
    suspend fun handled(place: Place): Step? {
        if (!place.isClass) return null
        val name = superTypes(place).firstNotNullOfOrNull { type -> libraries.firstNotNullOfOrNull { it.handled(type) } } ?: return null
        return steps(place).firstOrNull { it.member.name == name }
    }

    /** The code that runs when an object of the class is made. */
    suspend fun init(place: Place): Step? = steps(place).firstOrNull { it.member.isInit && it.member.writtenIn == place }

    // Members

    /** What is written in the class itself and in its companion object, or the one function that isn't in a class. */
    private suspend fun ownSteps(place: Place): List<Step> = remember("ownSteps", place) {
        read {
            val declaration = place.code.element ?: return@read emptyList()
            if (declaration !is KtClassOrObject) return@read listOfNotNull(declaration.toMember()?.let { Step(place, it) })
            val companions = (declaration as? KtClass)?.companionObjects.orEmpty()
            declaration.members().map { Step(place, it) } + companions.flatMap { companion -> companion.members().map { Step(companion.toPlace(), it) } }
        }
    }

    private fun KtClassOrObject.members(): List<Member> {
        val inEntries = (this as? KtClass)?.takeIf { it.isEnum() }?.declarations.orEmpty().filterIsInstance<KtEnumEntry>().flatMap { it.declarations }
        val written = (declarations + inEntries).filter { it is KtNamedFunction || it is KtProperty } + primaryConstructorParameters.filter { it.hasValOrVar() }
        return (written + this).filterNot { it.isPreview() }.mapNotNull { it.toMember() }
    }

    /** Everything the class has, with what it inherits from classes of the project. */
    suspend fun steps(place: Place): List<Step> = remember("steps", place) {
        val own = ownSteps(place)
        if (!place.isClass) return@remember own
        val inherited = parents(place).flatMap { parent -> ownSteps(parent).filter { it.place == parent && (it.member.hasCode || isState(it.member)) } }
        own + inherited.filter { (member(place, it.member) as? Found.Here)?.member == it.member }.map { Step(place, it.member) }
    }

    /** What a class has for something that it or a class above it declares. */
    sealed interface Found {
        class Here(val member: Member) : Found

        /** It is handed on to the object after `by`, which is of this type. */
        class Delegated(val to: Place, val asked: Asked) : Found

        data object Nowhere : Found
    }

    suspend fun member(place: Place, declared: Member): Found {
        if (declared.writtenIn == place) return Found.Here(declared)
        return remember("member", place to declared) {
            if (declared.isInit) return@remember Found.Here(declared)
            ask(place.code, Found.Nowhere) { declaration ->
                if (declaration !is KtClassOrObject) return@ask Found.Nowhere
                if (declaration.hasModifier(KtTokens.ACTUAL_KEYWORD) && declared.writtenIn.name == place.name) {
                    val actual = declaration.declarations.firstOrNull { (it as? KtNamedDeclaration)?.name == declared.name && it.hasSameParametersAs(declared.code.element) }
                    return@ask actual?.toMember()?.let(Found::Here) ?: Found.Nowhere
                }
                val symbol = declaration.classSymbol ?: return@ask Found.Nowhere
                // What is private to a class above it can only be meant itself.
                if (declared.code.element?.hasModifier(KtTokens.PRIVATE_KEYWORD) == true) return@ask Found.Here(declared)
                val match = symbol.memberScope.callables(Name.identifier(declared.name!!)).firstOrNull { it.declares(declared) } ?: return@ask Found.Nowhere
                if (match.origin == KaSymbolOrigin.DELEGATED) return@ask declaration.delegate(match) ?: Found.Nowhere
                match.source?.toMember()?.let(Found::Here) ?: Found.Nowhere
            }
        }
    }

    context(_: KaSession)
    private fun KtClassOrObject.delegate(function: KaCallableSymbol): Found.Delegated? {
        val owner = function.source?.ownerClass()?.classSymbol ?: return null
        val to = superTypeListEntries.filterIsInstance<KtDelegatedSuperTypeEntry>()
            .firstOrNull { entry -> entry.typeReference?.type?.sourceClass()?.classSymbol?.let { it == owner || it.isSubClassOf(owner) } == true }
            ?.delegateExpression ?: return null
        val type = to.expressionType ?: return null
        return type.sourceClass()?.let { Found.Delegated(it.toPlace(), BodyReader(this, libraries, ::isOurs).asked(type, to)) }
    }

    private fun KtDeclaration.hasSameParametersAs(other: KtDeclaration?): Boolean {
        fun KtDeclaration?.parameters() = (this as? KtNamedFunction)?.valueParameters?.map { it.typeReference?.text?.substringAfterLast('.') }
        return parameters() == other.parameters()
    }

    context(_: KaSession)
    private fun KaCallableSymbol.declares(member: Member): Boolean =
        (sequenceOf(this) + allOverriddenSymbols).any { it.source?.toMember() == member }

    /** Whether it returns nothing, so that others can only tell it something. */
    suspend fun isOneWay(member: Member): Boolean = remember("isOneWay", member) {
        ask(member.code, false) { declaration -> (declaration as? KtNamedFunction)?.symbol?.returnType?.isUnitType == true }
    }

    suspend fun isPrivate(member: Member): Boolean = read { member.code.element?.hasModifier(KtTokens.PRIVATE_KEYWORD) == true }

    /** For something `expect`, its `actual`s. */
    suspend fun actuals(member: Member): List<Member> = remember("actuals", member) {
        read {
            val declaration = member.code.element as? KtNamedDeclaration
            val name = declaration?.takeIf { it.hasModifier(KtTokens.EXPECT_KEYWORD) }?.fqName?.asString() ?: return@read emptyList()
            val all = if (declaration is KtNamedFunction) KotlinTopLevelFunctionFqnNameIndex.Helper[name, project, searchScope] else KotlinTopLevelPropertyFqnNameIndex.Helper[name, project, searchScope]
            all.filter { it.hasModifier(KtTokens.ACTUAL_KEYWORD) && isOurs(it) }.mapNotNull { it.toMember() }.sortedBy { it.key }
        }
    }

    /** Whether something in a ViewModel is state: it can change, or what it holds can. */
    suspend fun isState(member: Member): Boolean = remember("isState", member) {
        ask(member.code, false) { declaration ->
            val type = when (declaration) {
                // `val state: StateFlow<Int>` can have `field = MutableStateFlow(0)` on the next line.
                is KtProperty -> declaration.fieldDeclaration?.let { it.typeReference?.type ?: it.initializer?.expressionType }?.className() ?: declaration.symbol.returnType.className()
                is KtParameter -> if (declaration.hasValOrVar()) declaration.symbol.returnType.className() else null
                else -> null
            } ?: return@ask false
            // A coroutine that is kept so that it can be cancelled says nothing about what is on the screen.
            if (type.startsWith("kotlinx.coroutines.") && !type.startsWith("kotlinx.coroutines.flow.")) return@ask false
            type.substringAfterLast('.') in HOLDERS || (declaration as? KtProperty)?.isVar == true || (declaration as? KtParameter)?.isMutable == true
        }
    }

    /** Whether it is state for others to look at, and hands that on just as another class has it: `val state = shared.state`. */
    enum class Shown { NOT, ITS_OWN, HANDED_ON }

    suspend fun shown(member: Member): Shown = remember("shown", member) {
        ask(member.code, Shown.NOT) { declaration ->
            val property = declaration as? KtProperty ?: return@ask Shown.NOT
            if (property.hasModifier(KtTokens.PRIVATE_KEYWORD) || property.symbol.returnType.className()?.substringAfterLast('.') !in STATES) return@ask Shown.NOT
            val value = property.initializer ?: property.getter?.bodyExpression
            if (value is KtQualifiedExpression && value.collectDescendantsOfType<KtCallExpression>().isEmpty()) Shown.HANDED_ON else Shown.ITS_OWN
        }
    }

    /** Whether it has state for others to look at. */
    suspend fun showsState(place: Place): Boolean = remember("showsState", place) {
        ask(place.code, false) { declaration ->
            val symbol = (declaration as? KtClassOrObject)?.classSymbol ?: return@ask false
            symbol.memberScope.callables.any { it !is KaFunctionSymbol && it.returnType.className()?.substringAfterLast('.') in STATES }
        }
    }

    // Down

    /** What the code of [step] uses. With [words], only what has one of these names there. */
    suspend fun uses(step: Step, words: Set<String>? = null): List<Use> {
        val read = readUses(step.member, words)
        if (step.place == step.member.writtenIn) return read.map { use -> use.filledIn { null } }
        val arguments = typeArguments(step.place)
        return read.map { use -> use.filledIn { name -> arguments[step.member.writtenIn to name] } }
    }

    private suspend fun readUses(member: Member, words: Set<String>?): List<ReadUse> {
        if (!member.hasCode) return emptyList()
        // Whoever has read all of it needs no second look.
        if (words == null || answers["uses" to member] != null) return remember("uses", member) { readCode(member, null) }
        return remember("uses", member to words) { readCode(member, words) }
    }

    /** With several reads for a long function, so that a keystroke elsewhere only costs the last of them. */
    private suspend fun readCode(member: Member, words: Set<String>?): List<ReadUse> {
        val uses = ArrayList<ReadUse>()
        var version = -1L
        var next: Int? = 0
        while (next != null) {
            val from = next
            val (part, itsVersion) = ask(member.code, null) { declaration ->
                val current = declaration.containingKtFile.modificationStamp
                // Someone is typing in this very file, so the numbers may be wrong.
                BodyReader(declaration, libraries, ::isOurs).readPart(declaration.code(), words, if (current == version) from else 0) to current
            } ?: break
            if (part.from == 0) uses.clear()
            uses += part.uses
            next = part.next
            version = itsVersion
        }
        return uses
    }

    /** The project's classes that it has an object of, as a parameter, a variable or a property. */
    suspend fun holds(step: Step): List<Place> = remember("holds", step.member) {
        ask(step.member.code, emptyList()) { declaration ->
            val kept = when (declaration) {
                is KtNamedFunction -> declaration.valueParameters + declaration.collectDescendantsOfType<KtProperty>()
                is KtProperty -> listOf(declaration)
                is KtClassOrObject -> declaration.primaryConstructorParameters
                else -> emptyList()
            }
            kept.mapNotNull { (it as KtDeclaration).keptType()?.sourceClass()?.takeIf(::isOurs)?.toPlace() }.distinct()
        }
    }

    context(_: KaSession)
    private fun KtDeclaration.keptType(): KaType? = (symbol as? KaCallableSymbol)?.returnType

    // Up

    /**
     * Everywhere in the app that may use [step], by its name alone. Whether it does is for the caller to find out with
     * [uses]. Gives each file's as soon as it has them, so that a caller in a hurry keeps those.
     */
    suspend fun sites(step: Step, found: suspend (Site) -> Unit) {
        val member = step.member
        val name = member.name
        if (name == "invoke") {
            // `getBooks.value()` calls it too, if that is a `Lazy<GetBooks>`.
            for (holder in holders(step)) sites(setOf(holder.name), holder.file) { found(Site(it.place, it.member, words = null)) }
        }
        val words = if (name != null) setOf(name) else namesOf(step.place)
        if (words.any { it.isEmpty() }) return
        val (file, usage) = read { onlyFile(member.code.element) to if (member.isInit || member.code.element is KtNamedFunction) Usage.CALL else Usage.PROPERTY }
        // A name like `state` is in half of all files. Those that also name the class come first, in case time runs out.
        val near = if (step.place.isClass) (listOf(step.place) + parents(step.place) + heirs(step.place)).flatMap { namesOf(it) } else emptyList()
        sites(words, file, usage, near, found)
    }

    /** What the code of [from] would call [to]. Null if that can be behind any name, as an `invoke` is. */
    suspend fun wordsFor(to: Step, from: Step): Set<String>? {
        val name = to.member.name
        if (name == "invoke") return null
        // Whoever makes the source of the pages only names its class.
        val words = if (name == null || handled(to.place)?.member == to.member) namesOf(to.place) + setOfNotNull(name) else setOf(name)
        return words + read { from.member.code.element?.containingKtFile?.aliasesOf(words).orEmpty() }
    }

    /** `loadBooks` in `import com.example.load as loadBooks`. */
    private fun KtFile.aliasesOf(words: Set<String>): List<String> =
        importDirectives.filter { it.importedFqName?.shortName()?.asString() in words }.mapNotNull { it.aliasName }

    /** How something can be used, as far as that shows without types. Those take far longer. */
    private enum class Usage { CALL, PROPERTY, ANY }

    private fun Usage.fits(element: KtSimpleNameExpression, variables: LocalVariables): Boolean {
        val parent = element.parent
        // `state = state` in a call: the first one is the name of a parameter.
        if (parent is KtValueArgumentName) return false
        val isCallee = (parent as? KtCallExpression)?.calleeExpression == element
        val isReference = (parent as? KtCallableReferenceExpression)?.callableReference == element
        return when (this) {
            Usage.CALL -> isCallee || isReference || element is KtOperationReferenceExpression || element.getParentOfType<KtSuperTypeCallEntry>(strict = true, KtClassOrObject::class.java) != null
            Usage.PROPERTY -> !variables.hide(element)
            Usage.ANY -> true
        }
    }

    /** The parameters and variables called [name] in one file. A long function has many uses, so it looks at each block once. */
    private class LocalVariables(private val name: String) {
        /** Where the first one in a block is declared. */
        private val declared = HashMap<KtBlockExpression, Int>()

        /** Whether one of them hides everything else called that. */
        fun hide(element: KtSimpleNameExpression): Boolean {
            if ((element.parent as? KtQualifiedExpression)?.selectorExpression == element || element.parent is KtCallableReferenceExpression) return false
            return element.parents.takeWhile { it !is KtClassOrObject && it !is KtFile }.any { around ->
                when (around) {
                    is KtFunction -> around.valueParameters.any { it.name == name || it.destructuringDeclaration?.entries.orEmpty().any { entry -> entry.name == name } }
                    is KtBlockExpression -> declared.getOrPut(around) { around.firstVariable() } <= element.textRange.startOffset
                    else -> false
                }
            }
        }

        private fun KtBlockExpression.firstVariable(): Int = statements.firstOrNull { it is KtProperty && it.name == name }?.textRange?.endOffset ?: Int.MAX_VALUE
    }

    /** Where the class itself is named, in a type for instance. */
    suspend fun sitesOfClass(place: Place, found: suspend (Site) -> Unit) = sites(namesOf(place), read { onlyFile(place.code.element) }, found = found)

    /** Every class and top-level function of the app that names the class, apart from itself, DI, and code for other platforms. */
    suspend fun namedBy(place: Place): Set<Place> = remember("namedBy", place) {
        val found = ConcurrentHashMap.newKeySet<Place>()
        sitesOfClass(place) { site ->
            val user = site.place.outer ?: site.place
            if (user != place && user !in found && isForAndroid(user) && !isDefinition(site.member) && isNamedIn(site.member, place)) found += user
        }
        found.toSet()
    }

    /** Whether [member] really means [type], and not another class of that name or one inside it, such as `Books.State`. */
    private suspend fun isNamedIn(member: Member, type: Place): Boolean {
        val names = namesOf(type)
        return ask(member.code, false) { declaration ->
            declaration.collectDescendantsOfType<KtSimpleNameExpression> { it.getReferencedName() in names }.any { name ->
                val isOuter = name.parent.let { it is KtUserType && (it.parent as? KtUserType)?.qualifier == it }
                val named = when (val target = if (isOuter) null else name.mainReference.resolve()) {
                    is KtConstructor<*> -> target.getContainingClassOrObject()
                    is KtTypeAlias -> target.getTypeReference()?.type?.sourceClass()
                    else -> target as? KtClassOrObject
                }
                named != null && named.toPlace().let { it == type || it.outer == type }
            }
        }
    }

    /** Code that is also for others counts, and only what is for iOS alone or the like does not. */
    private suspend fun isForAndroid(place: Place): Boolean = read {
        place.code.virtualFile?.let(index::getModuleForFile)?.platform?.let { it.isCommon() || it.has<JvmPlatform>() } != false
    }

    /** The file with every use of something private. Null if they can be anywhere. */
    private fun onlyFile(declaration: KtDeclaration?): VirtualFile? =
        declaration?.takeIf { it.hasModifier(KtTokens.PRIVATE_KEYWORD) }?.containingFile?.originalFile?.virtualFile

    /** Only in [file], if there is one. */
    private suspend fun sites(words: Set<String>, file: VirtualFile?, usage: Usage = Usage.ANY, near: List<String> = emptyList(), found: suspend (Site) -> Unit) {
        val (first, rest) = read {
            if (file != null) return@read listOf(file).filter(::isOurs) to emptyList()
            val files = words.flatMapTo(LinkedHashSet()) { filesWithWord(it) }
            val close = near.flatMapTo(HashSet()) { filesWithWord(it) }
            files.partition { it in close }
        }
        for (files in listOf(first, rest)) coroutineScope {
            files.map { file -> async { read { sitesIn(file, words, usage) }.forEach { found(it) } } }.awaitAll()
        }
    }

    private fun filesWithWord(word: String): List<VirtualFile> =
        CacheManager.getInstance(project).getVirtualFilesWithWord(word, UsageSearchContext.IN_CODE, searchScope, true).filter(::isOurs).sortedBy { it.path }

    private fun sitesIn(file: VirtualFile, words: Set<String>, usage: Usage): List<Site> {
        val psi = ktFile(file) ?: return emptyList()
        val names = words + psi.aliasesOf(words)
        val found = LinkedHashSet<KtDeclaration>()
        for (name in names) {
            val variables = LocalVariables(name)
            for (element in psi.occurrences(name)) if (usage.fits(element, variables)) codeAround(element)?.let(found::add)
        }
        return found.filterNot { it.isPreview() }.mapNotNull { it.toMember() }.map { Site(it.writtenIn, it, names) }
    }

    private fun ktFile(file: VirtualFile): KtFile? = if (file.isValid) PsiManager.getInstance(project).findFile(file) as? KtFile else null

    private fun KtFile.occurrences(name: String): List<KtSimpleNameExpression> {
        val text = viewProvider.contents
        return StringSearcher(name, true, true).findAllOccurrences(text).toList().mapNotNull { offset ->
            (findElementAt(offset)?.parent as? KtSimpleNameExpression)?.takeIf { it.getReferencedName() == name }
        }
    }

    private data class Holder(
        val name: String,
        /** For something private, the only file it can be used in. */
        val file: VirtualFile?,
    )

    /**
     * What variables call an object with an `invoke`, as in `getBooks()`. The IDE can find these calls itself, but reads
     * every Kotlin file of the project if a use of the class isn't plain enough for it.
     */
    private suspend fun holders(step: Step): List<Holder> = remember("holders", step.place) {
        val types = listOf(step.place) + parents(step.place)
        types.flatMap { namesOf(it) }.distinct().flatMap { typeName ->
            read { filesWithWord(typeName) }.flatMap { file ->
                read {
                    ktFile(file)?.occurrences(typeName).orEmpty().mapNotNull { element ->
                        val variable = element.getParentOfType<KtCallableDeclaration>(strict = true, KtClassOrObject::class.java) ?: return@mapNotNull null
                        val name = variable.name?.takeIf { variable.isKept(element) } ?: return@mapNotNull null
                        val isGlobal = (variable is KtProperty && !variable.isLocal || variable is KtParameter && variable.hasValOrVar()) && !variable.hasModifier(KtTokens.PRIVATE_KEYWORD)
                        Holder(name, file.takeUnless { isGlobal })
                    }
                }
            }
        }.distinct()
    }

    /** Whether [type] says what is in the variable, and isn't only somewhere in its value. */
    private fun KtCallableDeclaration.isKept(type: PsiElement): Boolean = when (this) {
        is KtParameter -> typeReference?.isAncestor(type) == true
        is KtProperty -> typeReference?.isAncestor(type) == true || typeReference == null && (initializer?.isAncestor(type) == true || delegate?.isAncestor(type) == true)
        else -> false
    }

    // Dependency injection

    suspend fun definitions(place: Place): List<Definition> = remember("definitions", place) {
        val names = namesOf(place)
        val files = read {
            val named = names.flatMapTo(HashSet()) { filesWithWord(it) }
            definitionWords.flatMapTo(LinkedHashSet()) { word -> filesWithWord(word).filter { it in named } }.toList()
        }
        coroutineScope { files.map { file -> async { possibleDefinitions(file).filter { possible -> names.any { it in possible.names } }.mapNotNull { definition(it) } } }.awaitAll() }
            .flatten().filter { place in it.provides }
    }

    /** What looks like a definition. A module can have hundreds, and only those that name the class in question need a closer look. */
    private class PossibleDefinition(val library: LibraryRule, val code: SmartPsiElementPointer<KtElement>, val names: Set<String>)

    private suspend fun possibleDefinitions(file: VirtualFile): List<PossibleDefinition> = remember("possibleDefinitions", file) {
        read {
            val psi = ktFile(file)?.takeIf { isOurs(file) } ?: return@read emptyList()
            libraries.flatMap { library ->
                library.definitionsIn(psi).map { element -> PossibleDefinition(library, element.pointer(), element.collectDescendantsOfType<KtSimpleNameExpression>().mapTo(HashSet()) { it.getReferencedName() }) }
            }
        }
    }

    /** Whether [member] says how DI provides things. */
    suspend fun isDefinition(member: Member): Boolean = remember("isDefinition", member) {
        val file = member.code.virtualFile?.takeIf { fileMentions(it, definitionWords) } ?: return@remember false
        val possible = possibleDefinitions(file)
        val around = read { possible.filter { definition -> definition.code.element?.let(::codeAround) == member.code.element } }
        // What it provides may be a library's, or not plain to see, and it is still how that is made.
        around.any { possible -> ask(possible.code, false) { possible.library.isDefinition(it) } }
    }

    private val definitionWords = libraries.flatMap { it.definitionWords }.distinct()

    private suspend fun definition(possible: PossibleDefinition): Definition? = remember("definition", possible) {
        ask(possible.code, null) { possible.library.definition(it) }
    }

    // Storage

    /** The functions of the same class that fill what [step] reads. */
    suspend fun fillers(step: Step): List<Step> = remember("fillers", step) {
        ask(step.member.code, emptyList()) { declaration ->
            val store = step.place.code.element as? KtClassOrObject ?: return@ask emptyList()
            val read = declaration as? KtNamedFunction ?: return@ask emptyList()
            libraries.flatMap { it.fillers(read, store) }.mapNotNull { it.toMember() }.map { Step(step.place, it) }
        }
    }

    // Screens

    /** What generated code calls the destination of a composable. */
    suspend fun destination(step: Step): String? = remember("destination", step.member) {
        read { (step.member.code.element as? KtNamedFunction)?.let { function -> libraries.firstNotNullOfOrNull { it.destination(function) } } }
    }

    /** Whoever names [word], which has no declaration the project can see. */
    suspend fun whoNames(word: String): List<CodeLink> = namers(word) { true }

    /** Whoever names a class as `X::class` or makes one, outside the class itself. */
    suspend fun whoOpens(place: Place): List<CodeLink> = namers(place.shortName) { element ->
        element.getParentOfType<KtClassLiteralExpression>(strict = true) != null || (element.parent as? KtCallExpression)?.calleeExpression == element
    }.filterNot { it.name.startsWith(place.name + ".") }

    private suspend fun namers(word: String, filter: (KtSimpleNameExpression) -> Boolean): List<CodeLink> =
        read { filesWithWord(word) }.flatMap { file ->
            read { ktFile(file)?.occurrences(word).orEmpty().filter(filter).mapNotNull { codeAround(it)?.takeUnless { around -> around.isPreview() }?.link() } }
        }.distinctBy { it.name }

    suspend fun link(step: Step): CodeLink? = read { step.member.code.element?.link() }

    /** Where the arguments of a composable are set. */
    class Call(
        /** The code that calls it. */
        val from: Step,
        val uses: List<Use>,
        /** The parameters of [from] that it passes on. */
        val passes: Set<Int>,
    )

    /** Adds to [calls] what each call of [step] passes for its parameters, or only for those in [parameters]. */
    suspend fun arguments(step: Step, parameters: Set<Int>?, calls: MutableCollection<Call>) {
        val sites = ConcurrentLinkedQueue<Site>()
        sites(step) { sites += it }
        for (site in sites.sortedBy { it.member.key }) {
            calls += ask(site.member.code, emptyList()) { declaration ->
                val callee = step.member.code.element as? KtNamedFunction ?: return@ask emptyList()
                val reader = BodyReader(declaration, libraries, ::isOurs)
                declaration.code().flatMap { it.collectDescendantsOfType<KtCallExpression>() }.filter { site.words == null || it.calleeExpression?.text in site.words }.mapNotNull { call ->
                    val origins = reader.origins(call, callee).filterKeys { parameters == null || it in parameters }.values
                    if (origins.isEmpty()) return@mapNotNull null
                    Call(Step(site.place, site.member), origins.flatMap { it.uses }.map { use -> use.filledIn { null } }, origins.flatMapTo(HashSet()) { it.parameters })
                }
            }
        }
    }

    // Data

    /** A class that passes through a function. */
    class Passed(
        val link: CodeLink,
        /** Whether that is for certain. If not, it may only be a question to ask with, or the state of a screen. */
        val isCertain: Boolean,
    )

    /** The DTOs, entities and models that a function returns, takes or makes. */
    suspend fun data(step: Step): List<Passed> = remember("data", step.member) {
        val (returned, others) = ask(step.member.code, emptyList<Place>() to emptyList()) { declaration ->
            val symbol = declaration.symbol as? KaCallableSymbol ?: return@ask emptyList<Place>() to emptyList()
            val taken = (symbol as? KaFunctionSymbol)?.valueParameters.orEmpty().flatMap { it.returnType.classes() }
            val made = declaration.code().flatMap { it.collectDescendantsOfType<KtCallExpression>() }.mapNotNull { call ->
                (call.resolveToCall()?.successfulFunctionCallOrNull()?.symbol as? KaConstructorSymbol)?.returnType?.sourceClass()
            }
            fun places(classes: List<KtClassOrObject>) = classes.distinct().filter { isOurs(it) && it.isModel() }.map { it.toPlace() }
            places(symbol.returnType.classes()) to places(taken + made)
        }
        // Whatever travels only towards the data is a question, such as a filter. A model also comes back from somewhere.
        returned.map { Passed(CodeLink(it.name, it.code), isCertain = step.place.isClass) } +
            (others - returned.toSet()).filter { isReturned(it) }.map { Passed(CodeLink(it.name, it.code), isCertain = false) }
    }

    /** Not one of the cases of a sealed class, which says how something went and not what it is, nor where to navigate to. */
    context(_: KaSession)
    private fun KtClassOrObject.isModel(): Boolean = this is KtClass && (isData() || hasAnnotation("Entity", "Serializable", "JsonClass")) &&
        superTypeListEntries.none { entry ->
            val type = entry.typeReference?.type
            type?.sourceClass()?.hasModifier(KtTokens.SEALED_KEYWORD) == true || type?.className()?.startsWith("androidx.navigation") == true
        }

    /** Whether any function or property of the app says that it gives a [type], or is annotated as a DTO or an entity. */
    private suspend fun isReturned(type: Place): Boolean = remember("isReturned", type) {
        if (read { (type.code.element as? KtClassOrObject)?.hasAnnotation("Entity", "Serializable", "JsonClass") == true }) return@remember true
        read { filesWithWord(type.shortName) }.any { file ->
            read {
                ktFile(file)?.occurrences(type.shortName).orEmpty().any { element ->
                    val given = element.getParentOfType<KtCallableDeclaration>(strict = true, KtClassOrObject::class.java)
                    given !is KtParameter && given?.typeReference?.isAncestor(element) == true
                }
            }
        }
    }

    /** What a ViewModel keeps for its screen: `BookState` in `StateFlow<BookState>`, but nothing for a list of books. */
    suspend fun stateOf(member: Member): String? = remember("stateOf", member) {
        ask(member.code, null) { declaration ->
            val type = ((declaration as? KtProperty)?.symbol?.returnType as? KaClassType)?.takeIf { it.className()?.substringAfterLast('.') in STATES }
            type?.typeArguments?.firstOrNull()?.type?.className()
        }
    }

    // The start

    /** What the caret is in: a function, a property, or the class between them. Null outside a class. */
    suspend fun startAt(file: VirtualFile, offset: Int): Start? = read {
        val element = ktFile(file)?.findElementAt(offset) ?: return@read null
        val declaration = codeAround(element.documented()) ?: return@read null
        Start(declaration.link() ?: return@read null, declaration.toMember() ?: return@read null, file, element.textRange.startOffset)
    }

    /** With the caret in an annotation or a comment above a function, the user means that function. */
    private fun PsiElement.documented(): PsiElement =
        parentsWithSelf.lastOrNull { it is KtAnnotationEntry || it is KDoc }?.getParentOfType<KtDeclaration>(strict = true) ?: this

    class Start(val link: CodeLink, val member: Member, val file: VirtualFile, val offset: Int)

    /** The definition at the caret, the innermost if there are several. */
    suspend fun definitionAt(start: Start): Definition? {
        val definitions = possibleDefinitions(start.file)
        val around = read {
            definitions.mapNotNull { possible -> possible.code.element?.textRange?.takeIf { it.contains(start.offset) }?.let { possible to it.length } }.sortedBy { it.second }.map { it.first }
        }
        return around.firstNotNullOfOrNull { definition(it) }
    }

    // Helpers

    private fun KtDeclaration.link(): CodeLink? = ((this as? KtNamedDeclaration)?.fqName ?: containingClassOrObject?.fqName)?.let { CodeLink(it.asString(), pointer()) }

    /** Reads with types. Gives [otherwise] if somebody has deleted the code in the meantime. */
    private suspend fun <E : KtElement, T> ask(code: SmartPsiElementPointer<out E>, otherwise: T, answer: context(KaSession) (E) -> T): T = read {
        val element = code.element ?: return@read otherwise
        try {
            analyze(element) { answer(contextOf<KaSession>(), element) }
        } catch (e: Exception) {
            // These only mean that it has to stop, or to try again later.
            if (e is CancellationException || e is ControlFlowException || e is IndexNotReadyException) throw e
            // The Kotlin plugin fails on some code. That is no fault of ours, and the map can do without one function.
            LOG.warn("Can't read ${element.containingKtFile.name}", e)
            otherwise
        }
    }
}

private val LOG = logger<Code>()

/** What others can watch, which is how a ViewModel shows its state. */
private val STATES = HOLDERS + setOf("StateFlow", "State", "LiveData")
