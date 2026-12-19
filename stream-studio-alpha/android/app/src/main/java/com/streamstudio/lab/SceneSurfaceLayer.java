package com.streamstudio.lab;

import android.graphics.SurfaceTexture;
import android.view.Surface;

import com.pedro.encoder.input.gl.render.filters.BaseFilterRender;
import com.pedro.encoder.input.gl.render.filters.object.SurfaceFilterRender;

import java.util.function.Consumer;

/**
 * Java bridge for RootEncoder's filter package named "object".
 * Keeping the keyword-named package behind Java avoids Kotlin import parsing issues.
 */
final class SceneSurfaceLayer {
    private final SurfaceFilterRender delegate;

    SceneSurfaceLayer(Consumer<SurfaceTexture> onSurfaceReady) {
        delegate = new SurfaceFilterRender(onSurfaceReady::accept);
    }

    BaseFilterRender getRender() {
        return delegate;
    }

    Surface getSurface() {
        return delegate.getSurface();
    }

    void setDefaultBufferSize(int width, int height) {
        SurfaceTexture texture = delegate.getSurfaceTexture();
        if (texture != null) {
            texture.setDefaultBufferSize(width, height);
        }
    }

    void setScale(float widthPercent, float heightPercent) {
        delegate.setScale(widthPercent, heightPercent);
    }

    void setPosition(float xPercent, float yPercent) {
        delegate.setPosition(xPercent, yPercent);
    }

    void setAlpha(float alpha) {
        delegate.setAlpha(Math.max(0f, Math.min(1f, alpha)));
    }

    void setRotation(int degrees) {
        delegate.setRotation(degrees);
    }
}
