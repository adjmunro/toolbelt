package nz.adjmunro.toolbelt.bongocat

import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.RightGap
import com.intellij.ui.dsl.builder.bindIntValue
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.panel

/** Settings, Tools, Toolbelt, Bongo Cat. */
internal class BongoCatConfigurable : BoundSearchableConfigurable("Bongo Cat", "", "nz.adjmunro.toolbelt.settings.bongocat") {
    private val settings get() = BongoCatSettings.getInstance()

    override fun createPanel(): DialogPanel = panel {
        row("Size:") {
            spinner(BongoCatSettings.SIZES, 10)
                .bindIntValue({ settings.size }, { size -> settings.change { it.copy(size = size) } })
                .gap(RightGap.SMALL)
            label("%")
        }
        row("Opacity:") {
            spinner(BongoCatSettings.OPACITIES, 10)
                .bindIntValue({ settings.opacity }, { opacity -> settings.change { it.copy(opacity = opacity) } })
                .gap(RightGap.SMALL)
            label("%")
        }
        row {
            checkBox("BAM! effect")
                .bindSelected({ settings.state.bam }, { bam -> settings.change { it.copy(bam = bam) } })
                .comment("After ${Drumming.BAM_KEYS} or more quick keys and a pause.")
        }
    }
}
