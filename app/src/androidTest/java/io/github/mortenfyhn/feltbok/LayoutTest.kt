package io.github.mortenfyhn.feltbok

import android.app.Application
import android.content.res.Configuration
import android.graphics.Color.TRANSPARENT
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The screens from the checklist's "Large text and screen edges" with large text on a narrow phone
 *  (#201): no text cut off, overlapping or broken mid-word, nothing tappable under the navigation
 *  bar, and no dialog as wide as the screen. */
@RunWith(AndroidJUnit4::class)
class LayoutTest {
    @get:Rule(order = 0)
    val clearData = ClearAppDataRule()

    @get:Rule(order = 1)
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val problems = LinkedHashSet<String>()
    private var tag = ""

    /** Android 14's largest font size on a common narrow phone. */
    @Test
    fun largestTextWithGestureNavigation() = walk(widthDp = 360, fontScale = 2f, navBar = GESTURE)

    /** Android 13's largest font size and display size on a 1080 px phone. */
    @Test
    fun largestDisplaySizeWithThreeButtons() = walk(widthDp = 320, fontScale = 1.3f, navBar = THREE_BUTTON)

    private fun walk(widthDp: Int, fontScale: Float, navBar: String) {
        val before = shell("cmd overlay list").lineSequence().firstOrNull { "[x] $NAVBAR" in it }?.substringAfter("[x] ")
        useNavBar("$NAVBAR.$navBar")
        android.os.SystemClock.sleep(2000)   // for System UI to swap the bar and the app's insets to follow
        tag = "$widthDp-$navBar"
        try {
            screens(widthDp, fontScale)
        } finally {
            if (before != null) useNavBar(before)
        }
        assertTrue(problems.joinToString("\n", "\n"), problems.isEmpty())
    }

    private fun screens(widthDp: Int, fontScale: Float) {
        val vm = MainViewModel(ApplicationProvider.getApplicationContext<Application>())
        rule.runOnUiThread {
            rule.activity.enableEdgeToEdge(SystemBarStyle.dark(TRANSPARENT), SystemBarStyle.light(TRANSPARENT, TRANSPARENT))
        }
        // Android's own font scaling, with its curve: from Android 14, large text grows less than small.
        val config = Configuration(rule.activity.resources.configuration).apply { this.fontScale = fontScale }
        val largeText = Density(rule.activity.createConfigurationContext(config))
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides largeText) {
                Layout(content = { App(vm) }) { ms, c ->
                    val w = widthDp.dp.roundToPx()
                    val ps = ms.map { it.measure(c.copy(minWidth = w, maxWidth = w)) }
                    layout(w, c.maxHeight) { ps.forEach { it.place(0, 0) } }
                }
            }
        }
        val longest = vm.species.maxBy { it.norsk.length }
        rule.runOnUiThread { repeat(3) { vm.seedNote(longest) } }

        check("list")
        rule.onNodeWithText(Strings.Notes.feedback).performClick()
        check("feedback dialog")
        Espresso.pressBack()
        rule.runOnUiThread { vm.setSelection(vm.notes.map { it.id }) }
        check("selection")
        rule.runOnUiThread { vm.setSelection(emptyList()); vm.startAdd(); vm.pickSpecies(longest) }
        check("editor")
        rule.runOnUiThread { vm.changeSpecies() }
        rule.onNode(hasSetTextAction()).performTextInput("svarthvit fluesnapper")
        rule.mainClock.advanceTimeBy(500)   // past the search's debounce
        check("species search")
        rule.runOnUiThread { vm.pickSpecies(longest) }
        rule.onNodeWithText(Strings.Detail.time).performClick()
        check("time dialog")
        Espresso.pressBack()
        rule.runOnUiThread { vm.openCoObs() }
        check("co-observers")
        rule.runOnUiThread { vm.cancel(); vm.openExport() }
        check("export")
        rule.runOnUiThread { vm.closeExport(); vm.openCurrentLocalityPicker() }
        rule.onNodeWithText(Strings.Picker.newButton).performClick()
        check("new locality")
    }

    private fun nodes(m: SemanticsMatcher, unmerged: Boolean = false) =
        rule.onAllNodes(m, useUnmergedTree = unmerged).fetchSemanticsNodes()

    private fun check(where: String) {
        rule.waitForIdle()
        shot(where)
        textChecks(where)
        dialogChecks(where)
        navBarChecks(where)
    }

    private fun layoutOf(n: SemanticsNode): TextLayoutResult? {
        val out = mutableListOf<TextLayoutResult>()
        val get = n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: return null
        rule.runOnUiThread { get(out) }
        return out.firstOrNull()
    }

    private fun textChecks(where: String) {
        val texts = nodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), unmerged = true)
        for (n in texts) {
            val r = layoutOf(n) ?: continue
            val s = r.layoutInput.text.text
            // Not TextLayoutResult.hasVisualOverflow: it compares with the width the text was offered,
            // not the width it took, so it flags nearly every text. Android 13 reports an ellipsized
            // line's width before the "…", so those lines are left out.
            val wider = (0 until r.lineCount).any { !r.isLineEllipsized(it) && r.getLineRight(it) > r.size.width + 1 }
            val dropped = r.multiParagraph.didExceedMaxLines && r.layoutInput.overflow != TextOverflow.Ellipsis
            if (wider || dropped) problems += "$where: \"$s\" is cut off"
            // A hyphenated break is no mid-word break: Android picks it from the language's rules.
            if (r.layoutInput.style.hyphens != Hyphens.Auto) for (line in 0 until r.lineCount - 1) {
                val e = r.getLineEnd(line)
                if (e in 1 until s.length && s[e - 1].isLetter() && s[e].isLetter()) problems += "$where: \"$s\" breaks mid-word"
            }
        }
        // The version may overlap the footer's links on a long dev build (it's short on a release).
        val shown = texts.filter { !VERSION.matches(label(it)) && !hidden(it) && it.boundsInWindow.width > 0 && it.boundsInWindow.height > 0 }
        for (i in shown.indices) for (j in i + 1 until shown.size) {
            val (a, b) = shown[i] to shown[j]
            val overlap = a.boundsInWindow.intersect(b.boundsInWindow)
            // A line box's spacing above and below its letters may touch a neighbour's.
            val minH = minOf(a.boundsInWindow.height, b.boundsInWindow.height)
            if (rootOf(a) == rootOf(b) && overlap.width > 2 && overlap.height > minH / 4) {
                problems += "$where: \"${label(a)}\" overlaps \"${label(b)}\""
            }
        }
    }

    /** Under a layer that covers it and hides it from TalkBack, like the list under the export screen. */
    private fun hidden(n: SemanticsNode): Boolean = n.config.isClearingSemantics || n.parent?.let(::hidden) == true

    private fun rootOf(n: SemanticsNode): Int = n.parent?.let(::rootOf) ?: n.id

    private fun label(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.Text)?.joinToString().orEmpty()

    private fun dialogChecks(where: String) {
        val screenW = rule.activity.resources.displayMetrics.widthPixels
        val margin = with(rule.density) { 16.dp.toPx() }
        for (d in nodes(isDialog())) {
            if (d.boundsInWindow.width > screenW - 2 * margin) problems += "$where: a dialog is as wide as the screen"
        }
    }

    /** With every list scrolled to its end, nothing tappable is left under the navigation bar. */
    private fun navBarChecks(where: String) {
        for (s in nodes(hasScrollAction())) {
            val by = s.config[SemanticsActions.ScrollBy].action ?: continue
            rule.runOnUiThread { by(0f, 1e6f) }
        }
        rule.waitForIdle()
        val decor = rule.activity.window.decorView
        val nav = ViewCompat.getRootWindowInsets(decor)?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
        val navTop = decor.height - nav
        for (n in nodes(hasClickAction())) {
            val b = n.boundsInWindow
            if (b.height > 0 && b.bottom > navTop + 1 && b.top < decor.height) problems += "$where: \"${label(n)}\" is under the navigation bar"
        }
        shot("$where, end")
    }

    /** Saves the screen for a look by hand, from `adb pull /sdcard/Android/data/<package>/files`. */
    private fun shot(where: String) {
        val dir = rule.activity.getExternalFilesDir(null) ?: return
        nodes(isRoot()).indices.forEach { i ->
            val bmp = rule.onAllNodes(isRoot())[i].captureToImage().asAndroidBitmap()
            java.io.File(dir, "$tag $where-$i.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun useNavBar(overlay: String) {
        val _ = shell("cmd overlay enable-exclusive --category $overlay")
    }

    private fun shell(cmd: String): String =
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd).let { fd ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes().decodeToString() }
        }

    private companion object {
        val VERSION = Regex("""v\d+\.\d+\S*( \(.*\))?""")   // AppInfo, which R8 renames
        const val NAVBAR = "com.android.internal.systemui.navbar"
        const val GESTURE = "gestural"
        const val THREE_BUTTON = "threebutton"
    }
}
