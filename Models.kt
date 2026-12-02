package com.proca.launcher.data

import android.graphics.drawable.Drawable

 data class InstalledApp(
    val packageName: String,
    val label: String,
    val icon: Drawable
)

data class StudentSession(
    val userId: String,
    val email: String,
    val displayName: String,
    val accessToken: String,
    val refreshToken: String,
    val expiresAt: Long
)

data class SchoolInfo(
    val id: String,
    val name: String = "Your School",
    val welcomeTitle: String = "Welcome back",
    val tagline: String = "Managed by PROCA",
    val primaryColor: String = "#1D63ED",
    val accentColor: String = "#38BDF8"
)

data class AppPolicy(
    val version: Int = 1,
    val mode: String = "allowlist",
    val allowedPackages: Set<String> = emptySet(),
    val blockedPackages: Set<String> = emptySet(),
    val loaded: Boolean = false
) {
    fun allows(packageName: String): Boolean {
        if (!loaded) return false
        return if (mode == "allowlist") allowedPackages.isEmpty() || packageName in allowedPackages
        else packageName !in blockedPackages
    }
}
