package music.bili.app

import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.text.input.ImeAction
import org.json.JSONObject
import kotlin.math.abs

/** Only the accessibility surface and native gestures are available here.
 * A tag locates a control. Assertions inspect its value or the resulting screen. */
internal class ScenarioDriver(
    private val ui: ComposeTestRule,
    private val service: (String) -> Unit,
    private val pump: () -> Unit = {},
    private val afterInput: () -> Unit = {},
    private val timeoutMs: Long = 15_000
) {
    private fun SemanticsNode.content(): String {
        val values = mutableListOf<String>()
        config.getOrNull(SemanticsProperties.Text)?.forEach { values.add(it.text) }
        config.getOrNull(SemanticsProperties.ContentDescription)?.let { values.addAll(it) }
        config.getOrNull(SemanticsProperties.StateDescription)?.let { values.add(it) }
        children.forEach { values.add(it.content()) }
        return values.joinToString(" ")
    }

    private fun SemanticsNode.active(): Boolean? {
        config.getOrNull(SemanticsProperties.Selected)?.let { return it }
        config.getOrNull(SemanticsProperties.ToggleableState)?.let { return it == ToggleableState.On }
        return children.firstNotNullOfOrNull { it.active() }
    }

    private fun find(selector: SemanticsMatcher): List<SemanticsNode> =
        ui.onAllNodes(selector, useUnmergedTree = true).fetchSemanticsNodes(atLeastOneRootRequired = false)

    private fun node(id: String, index: Int = 0): SemanticsNodeInteraction {
        val selector = hasTestTag(id)
        waitFor(id) { find(selector).size > index }
        return ui.onAllNodes(selector, useUnmergedTree = true)[index]
    }

    // A partially clipped row can pass isDisplayed while its chips are
    // completely outside the vertical viewport. Check each scroll axis
    // separately. A wider or taller item only needs to fill its viewport.
    private fun readyForInput(target: SemanticsNodeInteraction): Boolean {
        if (!target.isDisplayed()) return false
        val node = target.fetchSemanticsNode()
        return ui.runOnUiThread {
            val parents = generateSequence(node.parent) { it.parent }.toList()
            val visible = node.boundsInRoot
            val horizontal = parents.firstOrNull {
                it.config.contains(SemanticsProperties.HorizontalScrollAxisRange)
            }
            val vertical = parents.firstOrNull {
                it.config.contains(SemanticsProperties.VerticalScrollAxisRange)
            }
            fun enough(clipped: Float, actual: Int, viewport: Float?): Boolean {
                if (clipped <= 0f || actual <= 0) return false
                if (viewport == null) return true
                return viewport > 0f && clipped + 1f >= 0.75f * minOf(actual.toFloat(), viewport)
            }
            enough(visible.width, node.size.width, horizontal?.boundsInRoot?.width) &&
                enough(visible.height, node.size.height, vertical?.boundsInRoot?.height)
        }
    }

    // performScrollTo() can spin without delivering a frame when the
    // Compose test clock is manual. Request the nearest real scroll action,
    // let the next frame lay out the item, and retry only until the deadline.
    private fun reveal(target: SemanticsNodeInteraction, label: String) {
        waitFor("scroll to $label") {
            if (readyForInput(target)) return@waitFor true
            val item = target.fetchSemanticsNode()
            ui.runOnUiThread {
                val parent = generateSequence(item.parent) { it.parent }
                    .firstOrNull { it.config.contains(SemanticsActions.ScrollBy) }
                    ?: error("No scrollable ancestor for $label")
                val x = parent.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange)
                val y = parent.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
                fun amount(range: ScrollAxisRange?, distance: Float) = when {
                    range == null -> 0f
                    range.reverseScrolling -> -distance
                    else -> distance
                }
                val delta = item.positionInRoot - parent.positionInRoot
                val dx = amount(x, delta.x + (item.size.width - parent.size.width) / 2f)
                val dy = amount(y, delta.y + (item.size.height - parent.size.height) / 2f)
                check(parent.config[SemanticsActions.ScrollBy].action?.invoke(dx, dy) == true) {
                    "Scroll action refused for $label"
                }
            }
            // The scroll action starts an animation. A tap while it is
            // moving would stop the scroll instead of pressing the button.
            if (!ui.mainClock.autoAdvance) ui.mainClock.advanceTimeBy(1_000L)
            pump()
            ui.waitForIdle()
            false
        }
    }

    private fun show(id: String, index: Int): SemanticsNodeInteraction {
        val target = node(id, index)
        if (!readyForInput(target)) {
            // A horizontal chip row can itself be below the viewport of a
            // vertical settings page. Reveal the row before its button.
            val row = SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange) and
                hasAnyDescendant(hasTestTag(id)) and hasAnyAncestor(
                    SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            if (find(row).isNotEmpty()) {
                reveal(ui.onAllNodes(row, useUnmergedTree = true).onFirst(), "row containing $id")
            }
            if (!readyForInput(target)) reveal(target, id)
        }
        return target.assertIsDisplayed()
    }

    private fun waitFor(message: String, condition: () -> Boolean) {
        try {
            ui.waitUntil(timeoutMs) {
                pump()
                condition()
            }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError("Timed out waiting for $message", error)
        }
    }

    private fun matches(step: JSONObject, target: SemanticsNode): Boolean = when {
        step.has("selected") -> target.active() == step.getBoolean("selected")
        step.has("text") -> target.content().contains(step.getString("text"))
        step.has("number") -> {
            val value = target.content().trim().removeSuffix("%").split(':')
                .fold(0.0) { a, b -> 60 * a + (b.toDoubleOrNull() ?: Double.NaN) }
            abs(value - step.getDouble("number")) <= step.getDouble("tolerance")
        }
        else -> error("Missing value assertion")
    }

    fun seconds(): Int {
        val label = node("player.position").fetchSemanticsNode().content().trim()
        return label.split(':').fold(0) { a, b -> a * 60 + b.toInt() }
    }

    private fun checkStep(s: JSONObject) {
        val index = s.optInt("index", 0)
        when {
            s.has("tap") -> show(s.getString("tap"), index).assertIsEnabled().performClick()
            s.has("input") -> {
                val field = show(s.getString("input"), index)
                field.performTextReplacement(s.getString("value"))
                pump()
                // Commit a single-line edit like a user. Search and multiline
                // actions are deliberately left to their own scenario steps.
                if (hasImeAction(ImeAction.Done).matches(field.fetchSemanticsNode())) {
                    field.performImeAction()
                    pump()
                }
                afterInput()
            }
            s.has("adjust") -> {
                val element = show(s.getString("adjust"), index)
                val range = element.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].range
                val target = range.start + (range.endInclusive - range.start) * s.getDouble("fraction").toFloat()
                element.performSemanticsAction(SemanticsActions.SetProgress) { check(it(target)) }
            }
            s.has("platform") -> service(s.getString("platform"))
            s.has("on") -> {
                val id = s.getString("on")
                waitFor(s.toString()) { find(hasTestTag(id)).getOrNull(index)?.let { matches(s, it) } == true }
            }
            s.has("expect") || s.has("absent") -> {
                val positive = s.has("expect")
                val value = s.getString(if (positive) "expect" else "absent")
                val selector = hasTestTag(value) or hasText(value) or hasContentDescription(value)
                waitFor(s.toString()) { find(selector).isNotEmpty() == positive }
            }
            else -> error("Unknown step $s")
        }
    }

    fun run(doc: JSONObject, id: String) {
        val steps = doc.getJSONArray(id)
        require(steps.length() >= 2)
        node("nav.library")
        node("playback.restore")
        for (i in 0 until steps.length()) {
            val step = steps.getJSONObject(i)
            try {
                // Each operation waits for its own observable precondition.
                // An extra idle barrier here can miss transient playback states.
                checkStep(step)
            } catch (failure: Throwable) {
                val tree = runCatching { ui.onRoot(useUnmergedTree = true).printToString().takeLast(5000) }.getOrNull()
                throw AssertionError("$id step ${i+1} $step\n$tree", failure)
            }
        }
    }
}
