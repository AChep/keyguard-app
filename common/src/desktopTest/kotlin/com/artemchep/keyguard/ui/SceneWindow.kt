package com.artemchep.keyguard.ui

import sun.misc.Unsafe
import java.awt.Window

/**
 * A window for [LocalComposeWindow], which the biometric prompt and the
 * skeletons read. The scene has no real one, and AWT may be headless, so
 * it is allocated without its constructor.
 */
internal val sceneWindow: Window by lazy {
    val field = Unsafe::class.java.getDeclaredField("theUnsafe")
    field.isAccessible = true
    (field.get(null) as Unsafe).allocateInstance(Window::class.java) as Window
}
