package nz.adjmunro.toolbelt.expectactual

import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import org.jetbrains.kotlin.config.IKotlinFacetSettings
import org.jetbrains.kotlin.config.KotlinModuleKind
import org.jetbrains.kotlin.idea.base.facet.implementedModules
import org.jetbrains.kotlin.idea.base.facet.isMultiPlatformModule
import org.jetbrains.kotlin.idea.facet.KotlinFacet
import org.jetbrains.kotlin.idea.facet.KotlinFacetModificationTracker
import org.jetbrains.kotlin.platform.TargetPlatform
import org.jetbrains.kotlin.platform.jvm.isJvm

/** A Kotlin source set as the last sync left it: one IDE module with a multiplatform Kotlin facet. */
class SourceSet internal constructor(
    val module: Module,
    /** `iosMain`, `jvmTest`. */
    val name: String,
    /** The Gradle path, such as `:shared`. */
    val gradleProject: String,
    val isTest: Boolean,
    private val platform: TargetPlatform?,
    private val kind: KotlinModuleKind,
) {
    /** Every source set this one refines, at any distance. */
    var above: Set<SourceSet> = emptySet()
        internal set

    /** Every source set that refines this one, at any distance. */
    var below: Set<SourceSet> = emptySet()
        internal set

    /** `ios` for iosMain. */
    val shortName: String = name.removeSuffix("Main").removeSuffix("Test").ifEmpty { name }

    /** The column this source set fills, when it is a target. */
    var targetName: String = shortName
        internal set

    val isJvm: Boolean get() = platform?.isJvm() == true

    /**
     * True if something is compiled from this source set directly. A shared source set can also have nothing
     * below it, when its targets are switched off on this machine. It needs no actuals then.
     */
    val isTarget: Boolean
        get() = below.isEmpty() &&
            !(kind == KotlinModuleKind.SOURCE_SET_HOLDER && (platform?.componentPlatforms?.size ?: 0) > 1)

    /** The targets that need an `actual` for an `expect` declared here. */
    val targets: List<SourceSet>
        get() = if (isTarget) listOf(this) else below.filter { it.isTarget }

    /** Where an `actual` for an `expect` declared here may be. */
    val actualSourceSets: Set<SourceSet>
        get() = if (isTarget) setOf(this) else below

    /** Where an `actual` that this target compiles may be, for an `expect` declared in [expectSourceSet]. */
    fun providersFor(expectSourceSet: SourceSet): List<SourceSet> =
        listOf(this) + above.filter { it in expectSourceSet.below }

    override fun toString(): String = "$gradleProject $name"
}

/** How the project's source sets refine each other. Empty for a project that is not multiplatform. */
class SourceSetGraph private constructor(private val byModule: Map<Module, SourceSet>) {
    val sourceSets: Collection<SourceSet> get() = byModule.values
    val isEmpty: Boolean get() = byModule.isEmpty()

    operator fun get(module: Module?): SourceSet? = module?.let(byModule::get)

    companion object {
        private val EMPTY = SourceSetGraph(emptyMap())

        /** Needs a read action. Cached until the project model changes. */
        fun get(project: Project): SourceSetGraph = CachedValuesManager.getManager(project).getCachedValue(project) {
            CachedValueProvider.Result.create(
                build(project),
                ProjectRootModificationTracker.getInstance(project),
                KotlinFacetModificationTracker.getInstance(project),
            )
        }

        private fun build(project: Project): SourceSetGraph {
            val sourceSets = ModuleManager.getInstance(project).modules
                .mapNotNull { module -> module.multiplatformSettings()?.let { module to sourceSet(module, it) } }
                .toMap()
            if (sourceSets.isEmpty()) return EMPTY

            // The facet links come from the sync. Gradle already lists indirect ones, but nothing promises that.
            val parents = sourceSets.values.associateWith { sourceSet ->
                sourceSet.module.implementedModules.mapNotNull(sourceSets::get)
                    // An actual in another Gradle project never counts.
                    .filter { it !== sourceSet && it.gradleProject == sourceSet.gradleProject }
            }
            for (sourceSet in sourceSets.values) sourceSet.above = closure(sourceSet, parents)
            for (sourceSet in sourceSets.values) {
                sourceSet.below = sourceSets.values.filterTo(LinkedHashSet()) { sourceSet in it.above }
            }
            nameTestTargets(sourceSets.values)
            return SourceSetGraph(sourceSets)
        }

        private fun closure(start: SourceSet, parents: Map<SourceSet, List<SourceSet>>): Set<SourceSet> {
            val seen = LinkedHashSet<SourceSet>()
            val queue = ArrayDeque(parents.getValue(start))
            while (queue.isNotEmpty()) {
                val next = queue.removeFirst()
                if (next !== start && seen.add(next)) queue += parents.getValue(next)
            }
            return seen
        }

        /** jvmTest shares the jvm column. androidUnitTest has no main source set of that name, so it keeps its own. */
        private fun nameTestTargets(sourceSets: Collection<SourceSet>) {
            val mainTargets = sourceSets.filter { !it.isTest }.mapTo(HashSet()) { it.gradleProject to it.shortName }
            for (sourceSet in sourceSets) {
                if (sourceSet.isTest && (sourceSet.gradleProject to sourceSet.shortName) !in mainTargets) {
                    sourceSet.targetName = sourceSet.name
                }
            }
        }

        private fun sourceSet(module: Module, settings: IKotlinFacetSettings): SourceSet {
            val suffix = module.name.substringAfterLast('.')
            return SourceSet(
                module = module,
                name = ANDROID_NAMES[suffix] ?: suffix,
                gradleProject = settings.externalProjectId.ifEmpty { module.name.substringBeforeLast('.') },
                isTest = settings.isTestModule,
                platform = settings.targetPlatform,
                kind = settings.kind,
            )
        }

        private fun Module.multiplatformSettings(): IKotlinFacetSettings? =
            KotlinFacet.get(this)?.configuration?.settings?.takeIf { it.isMultiPlatformModule }

        /** The old Android plugin names its IDE modules after its own source sets, not Kotlin's. */
        private val ANDROID_NAMES = mapOf(
            "main" to "androidMain",
            "unitTest" to "androidUnitTest",
            "androidTest" to "androidInstrumentedTest",
        )
    }
}

/** Project files in [sourceSets] only, libraries excluded. */
internal fun scopeOf(project: Project, sourceSets: Collection<SourceSet>): GlobalSearchScope =
    if (sourceSets.isEmpty()) GlobalSearchScope.EMPTY_SCOPE
    else GlobalSearchScope.union(sourceSets.map { it.module.moduleScope }).intersectWith(GlobalSearchScope.projectScope(project))
