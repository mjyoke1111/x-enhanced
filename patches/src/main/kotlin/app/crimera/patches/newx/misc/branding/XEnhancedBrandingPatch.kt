/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.newx.misc.branding

import app.crimera.patches.newx.utils.Constants.COMPATIBILITY_NEW_X
import app.crimera.patches.newx.utils.unsupportedOnMount
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.resourceFile
import app.morphe.patcher.patch.resourceXml
import app.morphe.patcher.patch.resourceXmlOrNull
import app.morphe.patches.all.misc.resources.addResourcesPatch
import app.morphe.util.ResourceGroup
import app.morphe.util.copyResources

/** Launcher densities X ships mipmaps for. */
private val DENSITIES = arrayOf("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi")

/**
 * Adaptive icon definitions X may ship under any of these directories. The `-v21` variant is the
 * one 12.51 uses; the others are kept so the patch keeps working if a build moves the file.
 */
private val ADAPTIVE_DIRS = arrayOf("mipmap-anydpi", "mipmap-anydpi-v21", "mipmap-anydpi-v26")

private const val FOREGROUND_RESOURCE = "@mipmap/ic_launcher_xenhanced_foreground"

/**
 * Replaces X's name and launcher icon with the X Enhanced branding.
 *
 * Unlike "NewX: Restore Twitter branding" this does not touch splashes, vectors, notification
 * icons or timeline artwork: it only renames the app and swaps the launcher icon, which is what
 * survives on the home screen after patching.
 */
@Suppress("unused")
val xEnhancedBrandingPatch =
    patch(
        name = "X Enhanced branding",
        description = "Renames the app to X Enhanced and replaces the launcher icon with the " +
            "X Enhanced logo. Do not enable this together with 'NewX: Restore Twitter branding'.",
        default = false,
    ) {
        unsupportedOnMount(default = false)
        compatibleWith(COMPATIBILITY_NEW_X)
        category("NewX patches")

        dependsOn(addResourcesPatch)

        execute {
            // 1. App name shown under the icon and in the launcher.
            resourceXml("AndroidManifest.xml").use { manifest ->
                manifest.elements("application").first().setAttribute("android:label", "X Enhanced")
            }

            // 2. Ship the icon set next to X's own mipmaps so the resource ids exist.
            DENSITIES.forEach { density ->
                copyResources(
                    "newx/xenhanced",
                    ResourceGroup(
                        "mipmap-$density",
                        "ic_launcher_xenhanced.webp",
                        "ic_launcher_xenhanced_round.webp",
                        "ic_launcher_xenhanced_foreground.webp",
                    ),
                )
            }

            // 3. Point the adaptive icon at our foreground. The existing background layer is kept,
            // so no colour resource is added and older builds without ic_launcher_background work.
            ADAPTIVE_DIRS.forEach { dir ->
                listOf("ic_launcher.xml", "ic_launcher_round.xml").forEach { file ->
                    resourceXmlOrNull("res/$dir/$file")?.use { doc ->
                        doc.elements("foreground").firstOrNull()
                            ?.setAttribute("android:drawable", FOREGROUND_RESOURCE)
                        doc.elements("monochrome").firstOrNull()
                            ?.setAttribute("android:drawable", FOREGROUND_RESOURCE)
                    }
                }
            }

            // 4. Replace the legacy raster icons that API < 26 launchers read.
            DENSITIES.forEach { density ->
                val square = resourceFile("res/mipmap-$density/ic_launcher_xenhanced.webp")
                val round = resourceFile("res/mipmap-$density/ic_launcher_xenhanced_round.webp")
                if (square.exists()) {
                    square.copyTo(
                        resourceFile("res/mipmap-$density/ic_launcher.webp", copy = false),
                        overwrite = true,
                    )
                }
                if (round.exists()) {
                    round.copyTo(
                        resourceFile("res/mipmap-$density/ic_launcher_round.webp", copy = false),
                        overwrite = true,
                    )
                }
            }
        }
    }
