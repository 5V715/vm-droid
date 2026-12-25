package dev.silas.vmdroid.vm

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.core.content.edit
import dev.silas.vmdroid.input.KeyCodes
import dev.silas.vmdroid.stream.VideoCodec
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
    /** The largest desktop that a browser's window gets. */
    val maxWidth: Int = 1920,
    val maxHeight: Int = 1200,
    /** Asks Android to run the VM's CPUs at full speed. */
    val cpuPriority: Boolean = false,
    /** Asks Android to back the VM's memory with huge pages. */
    val hugePages: Boolean = false,
    /** Keeps the phone's screen on, dimmed, while a browser is connected. Not a setting of the VM. */
    val keepScreenOn: Boolean = false,
    /** What the picture is encoded in, from the next browser connection on. Not a setting of the VM. */
    val videoCodec: VideoCodec = VideoCodec.H264,
) {
    val vm get() = VmSettings(graphics, memoryMib, layout, diskGib, cpuPriority, hugePages)
}

class SettingsStore(context: Context, private val diskInstalled: () -> Boolean) {
    private val preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(read(preferences))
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
            putInt("max width", new.maxWidth)
            putInt("max height", new.maxHeight)
            putBoolean("cpu priority", new.cpuPriority)
            putBoolean("huge pages", new.hugePages)
            putBoolean("keep screen on", new.keepScreenOn)
            putString("video codec", new.videoCodec.name)
        }
    }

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
        /** The stored settings. What was not stored, or is none of the choices, gets the default. */
        internal fun read(preferences: SharedPreferences): Settings {
            val size = sizeChoice(preferences.getInt("max width", 0), preferences.getInt("max height", 0))
            return Settings(
                GraphicsChoice.entries.find { it.name == preferences.getString("graphics", null) } ?: GraphicsChoice.AUTO,
                preferences.getInt("memory", 3072),
                preferences.getString("layout", null) ?: KeyCodes.defaultLayout(Locale.getDefault().country),
                preferences.getString("shared folder", null),
                preferences.getInt("disk", 0).takeIf { it in DISK_CHOICES } ?: 16,
                size.first,
                size.second,
                preferences.getBoolean("cpu priority", false),
                preferences.getBoolean("huge pages", false),
                preferences.getBoolean("keep screen on", false),
                VideoCodec.entries.find { it.name == preferences.getString("video codec", null) } ?: VideoCodec.H264,
            )
        }

        val MEMORY_CHOICES = listOf(2048, 3072, 4096, 6144)
        val DISK_CHOICES = listOf(8, 16, 32, 64)

        /** Width and height only go together. */
        val SIZE_CHOICES = listOf(1920 to 1200, 2560 to 1440, 3840 to 2160)

        /** What was stored, or the default if it is none of the choices. */
        fun sizeChoice(width: Int, height: Int): Pair<Int, Int> =
            (width to height).takeIf { it in SIZE_CHOICES } ?: SIZE_CHOICES.first()
    }
}
