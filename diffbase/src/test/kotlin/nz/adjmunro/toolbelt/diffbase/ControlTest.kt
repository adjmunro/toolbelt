package nz.adjmunro.toolbelt.diffbase

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.keymap.KeymapManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.impl.status.TextPanel
import com.intellij.testFramework.TestActionEvent
import com.intellij.vcs.git.actions.GitSingleRefActions
import com.intellij.vcs.log.CommitId
import com.intellij.vcs.log.VcsLogCommitSelection
import com.intellij.vcs.log.VcsLogDataKeys
import com.intellij.vcs.log.impl.HashImpl
import git4idea.GitReference
import git4idea.actions.branch.GitBranchActionsDataKeys
import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking

/** Everything the user touches: widget, switcher and actions. */
class ControlTest : GitTestCase() {
    private fun action(id: String) = ActionManager.getInstance().getAction("nz.adjmunro.toolbelt.diffbase.$id")!!

    private fun run(id: String, context: DataContext): Boolean {
        val action = action(id)
        val event: AnActionEvent = TestActionEvent.createEvent(action, context, null, "", ActionUiKind.NONE, null)
        inBackground { runReadActionBlocking { ActionUtil.updateAction(action, event) } }
        if (!event.presentation.isEnabledAndVisible) return false
        ActionUtil.performAction(action, event)
        settle()
        return true
    }

    private fun context(editor: Editor? = null, file: VirtualFile? = null): DataContext = SimpleDataContext.builder()
        .add(CommonDataKeys.PROJECT, project).add(CommonDataKeys.EDITOR, editor).add(CommonDataKeys.VIRTUAL_FILE, file).build()

    private fun stack() {
        repo.git("switch", "--quiet", "-c", "feat/one")
        repo.commit("One", "one.txt", "1\n")
        repo.git("update-ref", "refs/remotes/origin/feat/one", "HEAD")
        repo.git("switch", "--quiet", "-c", "feat/two")
        repo.commit("Two", "two.txt", "1\n")
    }

    private fun choices(): List<Choice> {
        val parent = inBackground { runBlocking { service.findParent(repository) } }
        return BaseSwitcher.choices(project, repository, parent)
    }

    fun `test the switcher lists everything, with the stack parent and the reason`() {
        stack()
        register()
        pick(Base.Commit(repo.head("main"), "Initial"))
        pick(Base.local("main", Base.Mode.DIRECT))
        assertEquals(
            listOf(
                "Off", "Uncommitted Changes (since the last commit)",
                "Stack Parent: feat/one (it is the nearest local branch below this one)", "Commit by Hash…",
                "Recent > main (direct)", "Recent > ${repo.head("main").take(8)} Initial",
                "Local Branches > feat/one", "Local Branches > main", "Remote Branches > origin/feat/one",
            ),
            choices().map { choice -> (choice.section?.let { "$it > " } ?: "") + choice.text + (choice.detail?.let { " ($it)" } ?: "") },
        )
    }

    fun `test choosing a row picks it, and the arrow offers both ways to use a branch`() {
        stack()
        register()
        val step = BaseSwitcher.Step(project, repository, choices(), {})
        val main = step.values.single { it.text == "main" }
        assertTrue(step.hasSubstep(main))
        assertNull(step.onChosen(main, true))
        step.finalRunnable!!.run()
        settle()
        assertEquals(Base.local("main"), store.active(repository.root.path, "feat/two"))
        assertEquals(listOf("A one.txt", "A two.txt"), changes())

        val ways = step.onChosen(main, false) as BaseSwitcher.Step
        assertEquals(listOf("From Where I Forked", "Direct"), ways.values.map { it.text })
        ways.onChosen(ways.values[1], true)
        ways.finalRunnable!!.run()
        settle()
        assertEquals(Base.local("main", Base.Mode.DIRECT), store.active(repository.root.path, "feat/two"))

        val again = BaseSwitcher.Step(project, repository, choices(), {})
        again.onChosen(again.values.first(), true)
        again.finalRunnable!!.run()
        assertFalse(service.isRunning)
    }

    fun `test the current base has the tick`() {
        stack()
        register()
        pick(Base.StackParent)
        val step = BaseSwitcher.Step(project, repository, choices(), {})
        assertEquals(listOf("Stack Parent: feat/one"), step.values.filter { step.getIconFor(it) == AllIcons.Actions.Checked }.map { it.text })
        assertEquals("Stack Parent: feat/one", step.values[step.defaultOptionIndex].text)
    }

    fun `test a commit can be typed as a short hash, tag or expression`() {
        repo.git("tag", "v1")
        val first = repo.head()
        repo.commit("Second")
        register()
        fun find(text: String) = inBackground { runBlocking { service.findCommit(repository, text) } }
        for (text in listOf(first, first.take(7), "v1", "HEAD~1")) {
            assertEquals(text, first, find(text)!!.hash)
            assertEquals("Initial", find(text)!!.subject)
        }
        for (text in listOf("nonsense", "--all", "HEAD:.gitignore")) assertNull(text, find(text))
    }

    fun `test what the widget says`() {
        fun text(resolution: Resolution?, base: Base = Base.local("main"), paused: Boolean = false, showRoot: Boolean = false) =
            WidgetText.of(RootStatus(base, resolution, paused, 2), "repo", showRoot)
        assertEquals("Diff: off", WidgetText.of(null, "repo", false).text)
        assertEquals("Diff: main", text(null).text)
        val found = text(Resolution.Found("c", "main", "Because."), paused = true, showRoot = true)
        assertEquals("Diff: main", found.text)
        assertEquals("repo: Because. 2 files. Waiting for the rebase to finish.", found.tooltip)
        val missing = text(Resolution.Missing("It is gone."))
        assertEquals("Diff: main", missing.text)
        assertEquals("It is gone.", missing.tooltip)
        assertEquals(AllIcons.General.Warning, missing.icon)
        val long = text(null, Base.local("feature/ABC-1234/" + "a-long-name-".repeat(6) + "end")).text
        assertEquals("Diff: feature/ABC-1…-long-name-a-long-name-end", long)
    }

    fun `test the widget follows the base and the branch`() {
        stack()
        register()
        val factory = StatusBarWidgetFactory.EP_NAME.extensionList.single { it.id == DiffBaseWidgetFactory.ID }
        assertTrue(factory.isAvailable(project))
        val widget = factory.createWidget(project, service.scope) as DiffBaseWidget
        try {
            widget.install(WindowManager.getInstance().getStatusBar(project) ?: statusBar())
            val panel = widget.component as TextPanel
            assertEquals("Diff: off", panel.text)
            pick(Base.StackParent)
            assertEquals("Diff: feat/one", panel.text)
            repo.git("switch", "--quiet", "main")
            refresh()
            waitUntil("the widget is off") { panel.text == "Diff: off" }
        } finally {
            Disposer.dispose(widget)
        }
        switchFeature(false)
        try {
            assertFalse(factory.isAvailable(project))
        } finally {
            switchFeature(true)
        }
    }

    private fun statusBar() = Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(StatusBar::class.java),
    ) { _, _, _ -> null } as StatusBar

    fun `test the toggle starts with uncommitted changes and then remembers`() {
        repo.write("a.txt", "1\n")
        register()
        assertTrue(run("Toggle", context()))
        assertEquals(Base.Uncommitted, store.active(repository.root.path, "main"))
        assertTrue(run("Toggle", context()))
        assertFalse(service.isRunning)
        store.turnOn(repository.root.path, "main", Base.StackParent)
        store.turnOff(repository.root.path, "main")
        assertTrue(run("Toggle", context()))
        assertEquals(Base.StackParent, store.active(repository.root.path, "main"))
    }

    fun `test next and previous difference`() {
        repo.commit("a", "a.txt", "1\n2\n3\n4\n5\n6\n7\n")
        repo.write("a.txt", "new\n1\n2\n4\n5\nsix\nsixer\n7\n")
        register()
        val editor = open("a.txt")
        assertFalse(run("Next", context(editor)))
        pick(Base.Uncommitted)
        editor.caretModel.moveToOffset(0)
        fun go(id: String): Int = run(id, context(editor)).let { editor.caretModel.logicalPosition.line }
        assertEquals(listOf(3, 5, 5), listOf(go("Next"), go("Next"), go("Next")))
        assertEquals(listOf(3, 0, 0), listOf(go("Previous"), go("Previous"), go("Previous")))
        // From the second line of a block it goes to the block above, not to the start of its own.
        editor.caretModel.moveToOffset(editor.document.text.indexOf("sixer"))
        assertEquals(3, go("Previous"))
    }

    private fun log(vararg hashes: String): DataContext {
        val selection = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(VcsLogCommitSelection::class.java)) { _, method, _ ->
            if (method.name == "getCommits") hashes.map { CommitId(HashImpl.build(it), repository.root) } else emptyList<Any>()
        } as VcsLogCommitSelection
        return SimpleDataContext.builder().setParent(context()).add(VcsLogDataKeys.VCS_LOG_COMMIT_SELECTION, selection).build()
    }

    fun `test since this commit, from the Git log`() {
        val first = repo.head()
        repo.commit("a", "a.txt", "1\n")
        register()
        assertFalse(run("SinceCommit", log(first, repo.head())))
        assertTrue(run("SinceCommit", log(first)))
        assertEquals(Base.Commit(first), store.active(repository.root.path, "main"))
        assertEquals(listOf("A a.txt"), changes())
    }

    fun `test the actions are in the log and branch menus and have no shortcuts`() {
        val manager = ActionManager.getInstance()
        fun ids(group: String) = (manager.getAction(group) as DefaultActionGroup).childActionsOrStubs.map { manager.getId(it) }
        assertContainsElements(ids("Vcs.Log.ContextMenu"), "nz.adjmunro.toolbelt.diffbase.SinceCommit")
        assertContainsElements(ids("Git.Branch"), "nz.adjmunro.toolbelt.diffbase.FromBranch")
        for (id in manager.getActionIdList("nz.adjmunro.toolbelt.diffbase.")) {
            assertEmpty(id, KeymapManager.getInstance().activeKeymap.getShortcuts(id).toList())
        }
    }

    /** What the branches popup gives the actions of a branch. */
    private fun branch(name: String): DataContext {
        val branch: GitReference = repository.branches.localBranches.single { it.name == name }
        return SimpleDataContext.builder().setParent(context())
            .add(GitSingleRefActions.SELECTED_REF_DATA_KEY, branch)
            .add(GitBranchActionsDataKeys.AFFECTED_REPOSITORIES, listOf(repository)).build()
    }

    fun `test highlight since fork, for a branch`() {
        stack()
        register()
        // The current branch has not forked from itself.
        assertFalse(run("FromBranch", branch("feat/two")))
        assertTrue(run("FromBranch", branch("main")))
        assertEquals(Base.local("main"), store.active(repository.root.path, "feat/two"))
    }

    fun `test everything is hidden while the feature is off`() {
        stack()
        register()
        switchFeature(false)
        try {
            for (id in listOf("Toggle", "Switch")) assertFalse(id, run(id, context()))
            assertFalse(run("SinceCommit", log(repo.head())))
            assertFalse(run("FromBranch", branch("main")))
        } finally {
            switchFeature(true)
        }
    }
}
