package dev.silas.vmdroid

import android.os.ParcelFileDescriptor

/** A descriptor that nothing is done with. The stub of Android cannot make one. */
internal fun descriptor(): ParcelFileDescriptor {
    val type = Class.forName("sun.misc.Unsafe")
    val unsafe = type.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
    return type.getMethod("allocateInstance", Class::class.java)
        .invoke(unsafe, ParcelFileDescriptor::class.java) as ParcelFileDescriptor
}
