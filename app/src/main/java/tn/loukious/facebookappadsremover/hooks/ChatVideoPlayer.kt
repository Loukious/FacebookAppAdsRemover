package tn.loukious.facebookappadsremover.hooks

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.Toast
import android.widget.VideoView
import tn.loukious.facebookappadsremover.core.L
import java.io.File
import kotlin.concurrent.thread

/** Plays one video in full screen: a tap pauses, back closes. The file is deleted afterwards. */
internal object ChatVideoPlayer {
    private const val TAG = "FBAR.Chat"
    private const val FOLDER = "fbar_view_once"

    /** [load] fills the file, off the main thread; [isWanted][load] turns false when the player is closed. */
    fun open(context: Context, load: (file: File, isWanted: () -> Boolean) -> Unit) {
        val activity = generateSequence(context) { (it as? ContextWrapper)?.baseContext }.firstNotNullOfOrNull { it as? Activity }
            ?: return L.w(TAG, "view-once video: no screen to show it on")
        val folder = File(activity.cacheDir, FOLDER)
        folder.listFiles()?.forEach { it.delete() }
        folder.mkdirs()
        val file = File.createTempFile("video", ".mp4", folder)
        val main = Handler(Looper.getMainLooper())

        val player = VideoView(activity)
        val spinner = ProgressBar(activity)
        val position = SeekBar(activity)
        val screen = FrameLayout(activity).apply {
            setBackgroundColor(Color.BLACK)
            keepScreenOn = true
            addView(player, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.CENTER))
            addView(spinner, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
            val edge = (24 * resources.displayMetrics.density).toInt()
            addView(position, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply { setMargins(edge, 0, edge, 2 * edge) })
        }
        val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        var open = true
        val follow = object : Runnable {
            override fun run() {
                if (!open) return
                if (!position.isPressed) position.progress = player.currentPosition
                main.postDelayed(this, 250)
            }
        }
        fun fail(reason: String) {
            L.w(TAG, "view-once video: $reason")
            if (!open) return
            Toast.makeText(activity, "Facebook could not load this video", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }

        position.visibility = SeekBar.INVISIBLE
        position.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, byUser: Boolean) {
                if (byUser) player.seekTo(progress)
            }
            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
        })
        player.setOnPreparedListener {
            spinner.visibility = ProgressBar.GONE
            position.max = player.duration.coerceAtLeast(1)
            position.visibility = SeekBar.VISIBLE
            player.start()
            main.post(follow)
            L.i(TAG, "view-once video: playing")
        }
        player.setOnErrorListener { _, what, _ -> fail("not playable ($what)"); true }
        screen.setOnClickListener { if (player.isPlaying) player.pause() else player.start() }
        dialog.setContentView(screen)
        dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        dialog.setOnDismissListener {
            open = false
            main.removeCallbacks(follow)
            player.stopPlayback()
            file.delete()
        }
        dialog.show()

        thread(name = "fbar-view-once") {
            val result = runCatching { load(file) { open } }
            main.post {
                if (!open) return@post Unit.also { file.delete() }
                // Addresses are private, so only the kind of failure is logged.
                result.onSuccess { player.setVideoURI(Uri.fromFile(file)) }
                    .onFailure { fail("not loaded: ${(it.cause ?: it).javaClass.simpleName}") }
            }
        }
    }
}
