package com.skyphone.overlay.input

import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import android.provider.Settings

internal data class LaunchCandidate(
    val packageName: String,
    val label: String,
)

internal enum class AppLaunchResolution {
    EXACT_PACKAGE,
    EXACT_LABEL,
    UNIQUE_PARTIAL_LABEL,
    SETTINGS,
    CAMERA,
    NOT_FOUND,
    AMBIGUOUS,
}

internal fun selectAppLaunch(
    query: String,
    hasPackageLaunchIntent: (String) -> Boolean,
    launcherCandidates: () -> List<LaunchCandidate>,
): Pair<AppLaunchResolution, LaunchCandidate?> {
    val q = query.trim()
    if (q.isEmpty()) return AppLaunchResolution.NOT_FOUND to null
    when (q.lowercase()) {
        "settings", "设置" -> return AppLaunchResolution.SETTINGS to null
        "camera", "相机" -> return AppLaunchResolution.CAMERA to null
    }
    if (hasPackageLaunchIntent(q)) {
        return AppLaunchResolution.EXACT_PACKAGE to LaunchCandidate(q, "")
    }
    val candidates = launcherCandidates().distinctBy { it.packageName }
    val exact = candidates.filter { it.label.equals(q, ignoreCase = true) }
    if (exact.size == 1) return AppLaunchResolution.EXACT_LABEL to exact.single()
    if (exact.size > 1) return AppLaunchResolution.AMBIGUOUS to null
    val partial = candidates.filter { it.label.contains(q, ignoreCase = true) }
    if (partial.size == 1) return AppLaunchResolution.UNIQUE_PARTIAL_LABEL to partial.single()
    if (partial.size > 1) return AppLaunchResolution.AMBIGUOUS to null
    return AppLaunchResolution.NOT_FOUND to null
}

internal object AppLauncher {
    const val SUCCEEDED = "succeeded"
    const val NOT_FOUND = "app_not_found"
    const val AMBIGUOUS = "app_ambiguous"
    const val LAUNCH_FAILED = "app_launch_failed"

    fun launch(context: Context, raw: String): String {
        val pm = context.packageManager
        val (resolution, candidate) = selectAppLaunch(
            query = raw,
            hasPackageLaunchIntent = { pkg ->
                runCatching { pm.getLaunchIntentForPackage(pkg) != null }.getOrDefault(false)
            },
            launcherCandidates = {
                val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                runCatching {
                    pm.queryIntentActivities(launcherIntent, 0).map { info ->
                        LaunchCandidate(
                            packageName = info.activityInfo.packageName,
                            label = info.loadLabel(pm).toString(),
                        )
                    }
                }.getOrDefault(emptyList())
            },
        )
        if (resolution == AppLaunchResolution.NOT_FOUND) return NOT_FOUND
        if (resolution == AppLaunchResolution.AMBIGUOUS) return AMBIGUOUS
        val intent = when (resolution) {
            AppLaunchResolution.SETTINGS -> Intent(Settings.ACTION_SETTINGS)
            AppLaunchResolution.CAMERA -> Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            else -> candidate?.let { runCatching { pm.getLaunchIntentForPackage(it.packageName) }.getOrNull() }
        } ?: return NOT_FOUND
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent); SUCCEEDED }.getOrDefault(LAUNCH_FAILED)
    }
}
