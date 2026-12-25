package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.common.settings.SettingCategory
import dev.brahmkshatriya.echo.common.settings.SettingOnClick
import dev.brahmkshatriya.echo.common.settings.SettingSwitch
import dev.brahmkshatriya.echo.common.settings.SettingTextInput
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** The upstream template referenced a nonexistent TestExtension. No external API required. */
class ExtensionUnitTest {
    @Test fun diagnosticsSettingsAreOptIn() = runBlocking {
        val settings = MockedSettings()
        val extension = SoundCloudExtension()
        extension.setSettings(settings)
        val off = extension.getSettingItems().filterIsInstance<SettingCategory>().single()
        assertEquals(1, off.items.size)
        val toggle = off.items.single() as SettingSwitch
        assertEquals("soundcloud_diagnostics", toggle.key)
        assertFalse(toggle.defaultValue)

        settings.putBoolean(toggle.key, true)
        val on = extension.getSettingItems().filterIsInstance<SettingCategory>().single()
        assertEquals(5, on.items.size)
        assertTrue(on.items.any { it is SettingTextInput })
        assertEquals(3, on.items.filterIsInstance<SettingOnClick>().size)
        assertTrue(settings.getString("soundcloud_diagnostic_report")!!.contains("SoundCloud Diagnostic Report"))

        settings.putBoolean(toggle.key, false)
        val disabled = extension.getSettingItems().filterIsInstance<SettingCategory>().single()
        assertEquals(1, disabled.items.size)
        assertEquals("", settings.getString("soundcloud_diagnostic_report"))
    }
}
