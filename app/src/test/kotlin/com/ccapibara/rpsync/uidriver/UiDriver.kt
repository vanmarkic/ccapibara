package com.ccapibara.rpsync.uidriver

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.longClick
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.ccapibara.rpsync.data.db.AppDatabase
import com.ccapibara.rpsync.data.db.PhotoEntity
import com.ccapibara.rpsync.domain.PhotoState
import com.ccapibara.rpsync.ui.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File

/**
 * Pilote d'interface pour les tests utilisateurs synthétiques : rejoue des gestes depuis l'écran
 * d'accueil (données factices), sauve une capture PNG et liste ce qui est à l'écran (« ◉ » = touchable).
 * Entrées : -Ddriver.out=/chemin.png -Ddriver.steps="text:Réglages|desc:Retour|scroll|back|type:abc"
 * Ignoré hors usage explicite (driver.out absent).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "fr-rFR-w390dp-h844dp-xxhdpi")
class UiDriver {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun drive() {
        val out = System.getProperty("driver.out") ?: return
        val steps = System.getProperty("driver.steps").orEmpty().split('|').map { it.trim() }.filter { it.isNotEmpty() }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        Seed.apply(ctx)
        ActivityScenario.launch(MainActivity::class.java).use { sc ->
            settle()
            for (s in steps) {
                val k = s.substringBefore(':'); val a = s.substringAfter(':', "")
                try {
                    when (k) {
                        "text", "desc" -> find(a).performClick()
                        "longtext" -> find(a).performTouchInput { longClick() }
                        "type" -> compose.onAllNodes(androidx.compose.ui.test.hasSetTextAction())[0].performTextInput(a)
                        "scroll" -> compose.onRoot().performTouchInput { swipeUp() }
                        "swipeleft" -> compose.onRoot().performTouchInput { swipeLeft() }
                        "swiperight" -> compose.onRoot().performTouchInput { swipeRight() }
                        // écarter / rapprocher deux doigts au centre de l'écran
                        "pinchout" -> compose.onRoot().performTouchInput { pinch(center - androidx.compose.ui.geometry.Offset(60f, 60f), center - androidx.compose.ui.geometry.Offset(300f, 300f), center + androidx.compose.ui.geometry.Offset(60f, 60f), center + androidx.compose.ui.geometry.Offset(300f, 300f)) }
                        "pinchin" -> compose.onRoot().performTouchInput { pinch(center - androidx.compose.ui.geometry.Offset(300f, 300f), center - androidx.compose.ui.geometry.Offset(60f, 60f), center + androidx.compose.ui.geometry.Offset(300f, 300f), center + androidx.compose.ui.geometry.Offset(60f, 60f)) }
                        "back" -> sc.onActivity { it.onBackPressedDispatcher.onBackPressed() }
                        else -> error("geste inconnu")
                    }
                } catch (e: Throwable) { println("\nImpossible : $s (${e.javaClass.simpleName}: ${e.message?.lineSequence()?.firstOrNull()})") }
                settle()
            }
            // Une feuille / un dialogue est une fenêtre à part, que captureToImage ne rend pas sous Robolectric :
            // on dessine nous-mêmes les vues de toutes les fenêtres, dans l'ordre, avec un voile entre elles.
            val base = compose.onAllNodes(isRoot())[0].captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, true)
            val canvas = android.graphics.Canvas(base)
            val views = runCatching {
                val wmg = Class.forName("android.view.WindowManagerGlobal")
                val inst = wmg.getMethod("getInstance").invoke(null)
                @Suppress("UNCHECKED_CAST")
                (wmg.getDeclaredField("mViews").apply { isAccessible = true }.get(inst) as List<android.view.View>).toList()
            }.getOrDefault(emptyList())
            for (v in views.drop(1)) {
                canvas.drawColor(0x66000000)
                val loc = IntArray(2); v.getLocationOnScreen(loc)
                canvas.save(); canvas.translate(loc[0].toFloat(), loc[1].toFloat()); v.draw(canvas); canvas.restore()
            }
            File(out).apply { parentFile?.mkdirs() }.outputStream().use { base.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val items = inventory()
            println("À L'ÉCRAN : ${items.size} éléments"); items.forEachIndexed { i, t -> println("  [${i + 1}] $t") }
            println("Capture : $out")
        }
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteractionCollection.onFirst() = this[0]

    /** Libellé exact d'abord (texte ou description, arbre fusionné), puis sous-chaîne ; le dernier trouvé gagne. */
    private fun find(a: String): androidx.compose.ui.test.SemanticsNodeInteraction {
        val cands = listOf(
            compose.onAllNodesWithText(a, substring = false),
            compose.onAllNodesWithContentDescription(a, substring = false),
            compose.onAllNodesWithText(a, substring = false, useUnmergedTree = true),
            compose.onAllNodesWithContentDescription(a, substring = false, useUnmergedTree = true),
            compose.onAllNodesWithText(a, substring = true),
            compose.onAllNodesWithContentDescription(a, substring = true),
        )
        val n = cands.first { it.fetchSemanticsNodes().isNotEmpty() }
        return n[n.fetchSemanticsNodes().size - 1]
    }

    private fun settle() { repeat(15) { compose.mainClock.advanceTimeBy(100); ShadowLooper.idleMainLooper(); compose.waitForIdle(); Thread.sleep(30) } }

    private fun inventory(): List<String> {
        val screen = compose.onAllNodes(isRoot()).fetchSemanticsNodes().first().boundsInRoot
        val items = mutableListOf<Pair<Rect, String>>()
        fun label(n: SemanticsNode): String {
            val c = n.config
            return listOfNotNull(
                c.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" "),
                c.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text },
                c.getOrNull(SemanticsProperties.EditableText)?.text?.let { "champ : « $it »" },
                c.getOrNull(SemanticsProperties.ToggleableState)?.let { "[$it]" },
                c.getOrNull(SemanticsProperties.Selected)?.let { if (it) "[sélectionné]" else null },
            ).joinToString(" ").replace(Regex("\\s+"), " ").trim()
        }
        fun visible(n: SemanticsNode) = n.boundsInRoot.let { it.width > 1 && it.height > 1 && it.overlaps(screen) }
        fun walk(n: SemanticsNode, inHandle: Boolean) {
            val handle = n.config.contains(SemanticsActions.OnClick) || n.config.contains(SemanticsActions.SetText)
            if (visible(n)) {
                if (handle && !inHandle) items += n.boundsInRoot to ("◉ " + label(n).ifEmpty { "(sans nom)" })
                else if (!inHandle && !handle) label(n).takeIf { it.isNotEmpty() }?.let { items += n.boundsInRoot to it }
            }
            n.children.forEach { walk(it, inHandle || handle) }
        }
        // un dialogue / une feuille ouverte masque ce qui est derrière : dernière racine
        val roots = compose.onAllNodes(isRoot(), useUnmergedTree = false).fetchSemanticsNodes()
        walk(roots.last(), false)
        // le texte d'un handle fusionné est déjà dans son libellé : arbre fusionné, enfants ignorés
        return items.sortedWith(compareBy({ it.first.top.toInt() / 8 }, { it.first.left })).map { it.second.take(90) }
    }
}

/** Jeu de données factice : 3 jours, JPG/CR3/MP4, états variés, vignettes en cache. */
object Seed {
    fun apply(ctx: Context) = runBlocking {
        val db = Room.databaseBuilder(ctx, AppDatabase::class.java, "rpsync.db").allowMainThreadQueries().build()
        val dao = db.photos()
        val thumbs = File(ctx.filesDir, "media-cache/thumbs").apply { mkdirs() }
        val days = listOf("2026-12-03" to 9, "2026-12-04" to 14, "2026-12-05" to 18)
        var n = 4700; val now = System.currentTimeMillis()
        for ((di, d) in days.withIndex()) for (i in 0 until d.second) {
            n++
            val ext = when { i % 9 == 4 -> "MP4"; i % 3 == 0 -> "CR3"; else -> "JPG" }
            val name = (if (ext == "MP4") "MVI_" else "IMG_") + n + "." + ext
            val state = when {
                di == 0 -> PhotoState.DOWNLOADED
                di == 1 && i < 10 -> PhotoState.DOWNLOADED
                di == 1 && i == 12 -> PhotoState.FAILED
                di == 2 && i < 3 -> PhotoState.DOWNLOADING
                else -> PhotoState.DISCOVERED
            }
            val uid = "k:seed$n"
            val e = PhotoEntity(uid = uid, cardPath = "sd/100CANON/$name", name = name, ext = ext,
                dir = "sd/100CANON", size = if (ext == "MP4") 12_930_776 else 2_793_303,
                captureDate = "${d.first}T${10 + i / 6}:${10 + (i * 7) % 50}:00", dayKey = d.first, sortKey = "${d.first}T${1000 + i}",
                state = state, lastError = if (state == PhotoState.FAILED) "HTTP 503 : Device busy" else null,
                failedFrom = if (state == PhotoState.FAILED) PhotoState.DOWNLOADING else null,
                sharedAt = if (di == 0 && i < 2) now - 86_400_000 else null, thumbCached = true,
                localUri = if (state == PhotoState.DOWNLOADED) "content://media/external/images/media/${n}" else null,
                downloadedAt = if (state == PhotoState.DOWNLOADED) now else null)
            dao.upsert(e)
            val f = File(thumbs, uid.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".jpg")
            val b = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888)
            val hue = ((n * 37) % 360).toFloat()
            val v = if (n % 2 == 0) .35f else .85f   // une photo sur deux sous-exposée (baguette)
            val c1 = Color.HSVToColor(floatArrayOf(hue, .5f, v)); val c2 = Color.HSVToColor(floatArrayOf((hue + 60) % 360, .6f, v * .5f))
            Canvas(b).drawRect(0f, 0f, 160f, 120f, Paint().apply { shader = LinearGradient(0f, 0f, 160f, 120f, c1, c2, Shader.TileMode.CLAMP) })
            f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        }
        // une photo prise à la verticale : vignette couchée en cache (comme l'appareil la fournit), sens connu = 6
        dao.byPath("sd/100CANON/IMG_4739.CR3").firstOrNull()?.let { dao.setOrientation(it.uid, 6) }
        dao.byPath("sd/100CANON/IMG_4738.JPG").firstOrNull()?.let { dao.setOrientation(it.uid, 6) }
        // une photo avec une version retouchée choisie pour le partage
        dao.byPath("sd/100CANON/IMG_4741.JPG").firstOrNull()?.let { p ->
            val id = dao.insertEdit(com.ccapibara.rpsync.data.db.EditEntity(photoUid = p.uid, remotePath = "/Photos/EOS RP/2026/2026-12-05/IMG_4741_auto.jpg", label = "Ombres +0,30 IL"))
            dao.setShareEdit(p.uid, id)
        }
        db.close()
    }
}
