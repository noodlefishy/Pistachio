package dev.pistachio.ink

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.options.Configurable
import javax.swing.BoxLayout
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JPanel

@State(
    name = "InkAssemblySettings",
    storages = [Storage("ink-assembly.xml")]
)
class InkSettings : PersistentStateComponent<InkSettings.State> {
    data class State(
        var diagnosticsEnable: Boolean = true,
        var diagnosticsStyleHints: Boolean = true
    )

    private var myState = State()

    override fun getState(): State = myState

    override fun loadState(state: State) {
        myState = state
    }

    var diagnosticsEnable: Boolean
        get() = myState.diagnosticsEnable
        set(value) {
            myState.diagnosticsEnable = value
        }

    var diagnosticsStyleHints: Boolean
        get() = myState.diagnosticsStyleHints
        set(value) {
            myState.diagnosticsStyleHints = value
        }

    companion object {
        fun getInstance(): InkSettings =
            ApplicationManager.getApplication().getService(InkSettings::class.java)
    }
}

class InkSettingsConfigurable : Configurable {
    private var panel: JPanel? = null
    private var enableBox: JCheckBox? = null
    private var styleHintsBox: JCheckBox? = null

    override fun getDisplayName(): String = "Ink Assembly"

    override fun createComponent(): JComponent {
        val p = JPanel()
        p.layout = BoxLayout(p, BoxLayout.Y_AXIS)
        val eBox = JCheckBox("Enable static safety analysis and assembler hazard warnings")
        val sBox = JCheckBox("Warn on Ink Assembly Style Guide violations (commas, hash spacing, implicit brackets)")
        p.add(eBox)
        p.add(sBox)
        panel = p
        enableBox = eBox
        styleHintsBox = sBox
        reset()
        return p
    }

    override fun isModified(): Boolean {
        val settings = InkSettings.getInstance()
        return enableBox?.isSelected != settings.diagnosticsEnable ||
            styleHintsBox?.isSelected != settings.diagnosticsStyleHints
    }

    override fun apply() {
        val settings = InkSettings.getInstance()
        settings.diagnosticsEnable = enableBox?.isSelected ?: true
        settings.diagnosticsStyleHints = styleHintsBox?.isSelected ?: true
    }

    override fun reset() {
        val settings = InkSettings.getInstance()
        enableBox?.isSelected = settings.diagnosticsEnable
        styleHintsBox?.isSelected = settings.diagnosticsStyleHints
    }

    override fun disposeUIResources() {
        panel = null
        enableBox = null
        styleHintsBox = null
    }
}
