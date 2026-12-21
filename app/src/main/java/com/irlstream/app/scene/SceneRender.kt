package com.irlstream.app.scene

import android.content.Context
import com.pedro.encoder.input.gl.render.RenderMode
import com.pedro.encoder.input.gl.render.filters.BaseFilterRender

/** A filter that can sit out a frame, so it costs nothing while it has nothing to change. */
interface SkippableFilter {
    /** True when the picture [inputTexId] goes on unchanged this frame. GL thread. */
    fun skip(inputTexId: Int): Boolean
}

/**
 * The whole scene as one RootEncoder filter. RootEncoder adds and removes filters one per drawn frame, so viewers
 * would see a changing scene in between (without its blackout cover, too); here [filters] changes as a whole,
 * between two frames.
 *
 * RootEncoder also draws every filter twice per frame while the preview is on: once for the stream and once for the
 * screen. This one draws for the stream only, and [preview] hands the same picture to the screen.
 */
class SceneRender : BaseFilterRender() {
    /** What to draw, bottom first. Filters that are no longer in the list are released, so never put one back. */
    @Volatile var filters: List<BaseFilterRender> = emptyList()

    private lateinit var context: Context
    private var active: List<BaseFilterRender> = emptyList()
    private var outputTexId = 0

    /** Shows this scene in the preview without drawing it again. Added after this filter. */
    val preview: BaseFilterRender = object : BaseFilterRender() {
        init {
            renderMode = RenderMode.PREVIEW
        }

        override fun initGlFilter(context: Context) {}
        override fun initFBOLink() {}
        override fun draw() {}
        override fun drawFilter() {}
        override fun disableResources() {}
        override fun release() {}
        override fun getTexId(): Int = outputTexId
    }

    init {
        renderMode = RenderMode.OUTPUT
    }

    override fun initGlFilter(context: Context) {
        this.context = context
    }

    override fun initFBOLink() {} // the filters bring their own

    override fun draw() {
        val wanted = filters
        if (wanted !== active) {
            val before = active
            active = wanted
            before.filter { it !in wanted }.forEach { it.releaseFilter() }
            wanted.filter { it !in before }.forEach {
                it.initGl(width, height, context, previewWidth, previewHeight)
                it.initFBOLink()
            }
        }
        var tex = previousTexId
        for (filter in wanted) {
            filter.previousTexId = tex
            if (filter is SkippableFilter && filter.skip(tex)) continue
            filter.draw()
            tex = filter.texId
        }
        outputTexId = tex
    }

    override fun getTexId(): Int = outputTexId

    override fun drawFilter() {}

    override fun disableResources() {}

    override fun release() {
        active.forEach { it.releaseFilter() }
        active = emptyList()
        filters = emptyList()
    }
}
