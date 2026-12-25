package nz.adjmunro.toolbelt.palette;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.options.advanced.AdvancedSettings;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.toolWindow.InternalDecoratorImpl;
import com.intellij.openapi.wm.impl.SquareStripeButton;
import com.intellij.openapi.wm.impl.ToolWindowManagerImpl;
import com.intellij.toolWindow.ToolWindowPane;
import com.intellij.ui.MouseDragHelper;
import com.intellij.ui.ComponentUtil;

import java.awt.Component;

/**
 * What Kotlin may not call, because the platform marks it internal to its own module. Java can. If a later IDE changes
 * one of these, the call throws a LinkageError, and whoever makes it says that palettes don't work there.
 */
final class PlatformInternals {
    private PlatformInternals() {
    }

    /** There is no public way to give the IDE another place for tool windows. */
    static void addPane(ToolWindowManagerImpl manager, ToolWindowPane pane, Disposable parent) {
        manager.addToolWindowPane$intellij_platform_ide_impl(pane, parent);
    }

    /** The tool window that a drag from here would take along: its header, unless the user has turned that off, or its button. */
    static ToolWindow draggableAt(Component component) {
        if (component == null || !MouseDragHelper.isComponentDraggable(component)) return null;
        if (component instanceof SquareStripeButton) return ((SquareStripeButton) component).getToolWindow();
        if (!AdvancedSettings.getBoolean("ide.tool.window.header.dnd")) return null;
        InternalDecoratorImpl decorator = ComponentUtil.getParentOfType(InternalDecoratorImpl.class, component);
        return decorator == null ? null : decorator.toolWindow;
    }
}
