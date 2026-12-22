package dev.silas.vmdroid.vm

import android.content.Context
import android.os.Build
import androidx.core.content.edit
import dev.silas.vmdroid.input.KeyCodes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

data class Settings(
    val graphics: GraphicsChoice,
    val memoryMib: Int,
    val layout: String,
    /** The folder Linux sees at ~/Android, as Android's folder picker gave it. */
    val sharedFolder: String? = null,
    /** The most that Linux can store. Fixed once it is installed. */
    val diskGib: Int = 16,
) {
    val vm get() = VmSettings(graphics, memoryMib, layout, diskGib)
}

class SettingsStore(context: Context, private val diskInstalled: () -> Boolean) {
    private val preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(
        Settings(
            GraphicsChoice.entries.find { it.name == preferences.getString("graphics", null) } ?: GraphicsChoice.AUTO,
            preferences.getInt("memory", 3072),
            preferences.getString("layout", null) ?: KeyCodes.defaultLayout(Locale.getDefault().country),
            preferences.getString("shared folder", null),
            preferences.getInt("disk", 0).takeIf { it in DISK_CHOICES } ?: 16,
        ),
    )
    val current: StateFlow<Settings> = mutable

    fun update(change: Settings.() -> Settings) {
        val old = mutable.value
        val new = old.change().let { if (diskInstalled()) it.copy(diskGib = old.diskGib) else it }
        mutable.value = new
        preferences.edit {
            putString("graphics", new.graphics.name)
            putInt("memory", new.memoryMib)
            putString("layout", new.layout)
            putString("shared folder", new.sharedFolder)
            putInt("disk", new.diskGib)
        }
    }

    /** Returns whether Linux was already started from a newer image than [version]. */
    fun isOlderImage(version: Int): Boolean {
        val newest = preferences.getInt("image version", 0)
        if (version > newest) preferences.edit { putInt("image version", version) }
        return version < newest
    }

    /** For a new install, which starts from whatever image there is. */
    fun forgetImageVersion() = preferences.edit { remove("image version") }

    /**
     * GPU modes that failed. Forgotten when Android changes, since an update may fix them; app updates
     * keep them, so a new build starts without trying them again. The settings can forget them too.
     */
    private val brokenKey = "broken ${Build.FINGERPRINT}"
    private val mutableBroken = MutableStateFlow(preferences.getStringSet(brokenKey, null)?.toSet() ?: emptySet())
    val brokenGpuModes: StateFlow<Set<String>> = mutableBroken

    fun markBroken(name: String) = saveBroken(mutableBroken.value + name)

    fun forgetBroken() = saveBroken(emptySet())

    private fun saveBroken(names: Set<String>) {
        mutableBroken.value = names
        preferences.edit {
            preferences.all.keys.filter { it.startsWith("broken ") }.forEach(::remove)
            putStringSet(brokenKey, names)
        }
    }

    companion object {
        val MEMORY_CHOICES = listOf(2048, 3072, 4096, 6144)
        val DISK_CHOICES = listOf(8, 16, 32, 64)
    }
}
