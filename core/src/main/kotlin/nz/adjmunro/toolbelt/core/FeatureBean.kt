package nz.adjmunro.toolbelt.core

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.RequiredElement
import com.intellij.util.xmlb.annotations.Attribute

/** The `<feature>` entry a module puts in its XML. */
class FeatureBean {
    @Attribute
    @RequiredElement
    @JvmField
    var id: String = ""

    @Attribute
    @RequiredElement
    @JvmField
    var displayName: String = ""

    @Attribute
    @JvmField
    var description: String = ""

    companion object {
        val EP_NAME: ExtensionPointName<FeatureBean> = ExtensionPointName("nz.adjmunro.toolbelt.feature")
    }
}
