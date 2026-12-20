package dev.pistachio.ink

import com.intellij.lang.Language
import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.openapi.util.IconLoader
import javax.swing.Icon

object InkLanguage : Language("Ink") {
    override fun getDisplayName(): String = "Ink Assembly"
}

object InkIcons {
    @JvmField
    val FILE: Icon = IconLoader.getIcon("/icons/ink.svg", InkIcons::class.java)
}

class InkFileType private constructor() : LanguageFileType(InkLanguage) {
    override fun getName(): String = "Ink Assembly"
    override fun getDescription(): String = "Pistachio Ink Assembly (.lx) file"
    override fun getDefaultExtension(): String = "lx"
    override fun getIcon(): Icon = InkIcons.FILE

    companion object {
        @JvmField
        val INSTANCE = InkFileType()
    }
}
