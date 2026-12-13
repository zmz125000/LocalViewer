package com.hippo.ehviewer.ui.music

/** Only a video interruption requests automatic resume. Reset on manual pause or track replacement. */
internal class MusicInterruption {
    enum class Action { Pause, Resume, None }

    private var resumeAfterVideo = false

    fun reset() {
        resumeAfterVideo = false
    }

    fun update(wantsPlayback: Boolean, videoBlocks: Boolean, backgroundBlocks: Boolean): Action {
        if (videoBlocks || backgroundBlocks) {
            if (!wantsPlayback) return Action.None
            if (videoBlocks) resumeAfterVideo = true
            return Action.Pause
        }
        if (!resumeAfterVideo) return Action.None
        reset()
        return if (wantsPlayback) Action.None else Action.Resume
    }
}
