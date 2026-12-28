package com.artemchep.keyguard.platform

actual val isPortable: Boolean = CurrentPlatform == Platform.Desktop.Windows &&
    System.getProperty("keyguard.distribution") == "portable"
