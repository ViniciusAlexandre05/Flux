package com.pcbsolderview.desktop

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.unit.Density
import com.pcbsolderview.BoardViewModel
import com.pcbsolderview.Status
import com.pcbsolderview.Tool
import com.pcbsolderview.desktop.DesktopTestSupport.await
import com.pcbsolderview.desktop.DesktopTestSupport.awaitBoard
import com.pcbsolderview.ui.BoardScreen
import com.pcbsolderview.ui.PcbTheme
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/** PC Select / Move tools (V / H) and Start screen › ⋮ › Clear annotations and statuses. */
@OptIn(ExperimentalComposeUiApi::class)
class ToolsTest {

    private fun openSimple(): BoardViewModel {
        val vm = DesktopTestSupport.vm()
        DesktopTestSupport.onVm { vm.open(listOf(DesktopTestSupport.sample("synthetic/simple"))) }
        vm.awaitBoard()
        return vm
    }

    @Test
    fun selectClicksSelectAndMoveClicksLeaveTheSelectionAlone() {
        val vm = openSimple()
        val parts = vm.state.value.scene!!.board.components
        val (a, b) = parts[0] to parts[1]
        DesktopTestSupport.onVm { vm.setTool(Tool.SELECT); vm.onBoardTap(a.position.x.toDouble(), a.position.y.toDouble(), 500.0) }
        assertEquals(a.refDes, vm.await { it.selected != null }.selected?.refDes)

        DesktopTestSupport.onVm { vm.setTool(Tool.MOVE); vm.onBoardTap(b.position.x.toDouble(), b.position.y.toDouble(), 500.0) }
        assertEquals(a.refDes, vm.state.value.selected?.refDes, "Move tool: a click selects nothing")
        // Switching to Move keeps the selection; back to Select, clicks select again.
        DesktopTestSupport.onVm { vm.setTool(Tool.SELECT); vm.onBoardTap(b.position.x.toDouble(), b.position.y.toDouble(), 500.0) }
        assertEquals(b.refDes, vm.await { it.selected?.refDes == b.refDes }.selected?.refDes)
        vm.close()
    }

    /** Left drag: Select draws a box (the board stays put), Move pans. Renders ui-tool-select.png / ui-tool-move.png. */
    @Test
    fun leftDragDrawsABoxWithSelectAndPansWithMove() {
        fun dragShot(tool: Tool): Pair<Bitmap, Bitmap> {
            val vm = openSimple()
            DesktopTestSupport.onVm { vm.setTool(tool) }
            val scene = ImageComposeScene(1400, 900, Density(1f)) {
                val state by vm.state.collectAsState()
                val appearance by vm.appearance.collectAsState()
                PcbTheme(appearance) { BoardScreen(state = state, vm = vm, openFiles = {}) }
            }
            try {
                var t = 0L
                fun frames(n: Int): Image { var img: Image? = null; repeat(n) { img = scene.render(t); t += 50_000_000L; Thread.sleep(20) }; return img!! }
                val before = Bitmap.makeFromImage(frames(30))
                val from = Offset(450f, 300f); val to = Offset(850f, 600f)
                val primary = PointerButtons(isPrimaryPressed = true)
                scene.sendPointerEvent(PointerEventType.Press, from, type = PointerType.Mouse, buttons = primary, button = PointerButton.Primary)
                for (i in 1..20) {
                    scene.sendPointerEvent(PointerEventType.Move, from + (to - from) * (i / 20f), type = PointerType.Mouse, buttons = primary)
                    frames(1)
                }
                scene.sendPointerEvent(PointerEventType.Release, to, type = PointerType.Mouse, button = PointerButton.Primary)
                val img = frames(20)
                File(DesktopTestSupport.renders, "ui-tool-${tool.name.lowercase()}.png").writeBytes(img.encodeToData(EncodedImageFormat.PNG)!!.bytes)
                return before to Bitmap.makeFromImage(img)
            } finally {
                scene.close()
                vm.close()
            }
        }

        /** Share of sample pixels in the top-left area (outside the box) that changed. */
        fun changed(p: Pair<Bitmap, Bitmap>): Double {
            var diff = 0; var total = 0
            for (y in 120 until 290 step 6) for (x in 120 until 440 step 6) { total++; if (p.first.getColor(x, y) != p.second.getColor(x, y)) diff++ }
            return diff.toDouble() / total
        }
        val select = changed(dragShot(Tool.SELECT))
        val move = changed(dragShot(Tool.MOVE))
        assertTrue(select < 0.02, "Select: the board moved ($select)")
        assertTrue(move > 0.05, "Move: the board did not move ($move)")
    }

    @Test
    fun clearFromTheStartScreenDeletesStatusesAndDrawingsOnly() {
        val dirs = DesktopTestSupport.tempDirs()
        val vm = DesktopTestSupport.vm(dirs)
        DesktopTestSupport.onVm { vm.open(listOf(DesktopTestSupport.sample("synthetic/simple"))) }
        val parts = vm.awaitBoard().scene!!.board.components.map { it.refDes }
        DesktopTestSupport.onVm { vm.setMark(parts[0], Status.OK.argb); vm.setMark(parts[1], Status.PROBLEM.argb) }
        DesktopTestSupport.onVm { vm.addStroke(listOf(1000.0 to 1000.0, 5000.0 to 4000.0), 300f) }
        vm.await { it.marks.size == 2 && it.strokes.size == 1 }
        DesktopTestSupport.onVm { vm.closeBoard() }
        val item = vm.await { it.scene == null && it.recents.singleOrNull()?.let { r -> r.ok == 1 && r.drawings == 1 } == true }.recents.single()

        DesktopTestSupport.onVm { vm.clearRecentAnnotations(item.board) }
        val cleared = vm.await { s -> s.recents.singleOrNull()?.let { it.ok + it.problems + it.drawings == 0 } == true }.recents.single()
        assertEquals(item.board.boardKey, cleared.board.boardKey, "the board stays in the list")

        DesktopTestSupport.onVm { vm.openRecent(cleared.board) }
        val s = vm.awaitBoard()
        assertTrue(s.marks.isEmpty() && s.strokes.isEmpty(), "reopened board has no statuses or drawings")
        vm.close()
    }
}
