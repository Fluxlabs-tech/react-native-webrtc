package com.oney.WebRTCModule;

import androidx.annotation.Nullable;

import com.facebook.react.bridge.Arguments;
import com.facebook.react.bridge.WritableMap;
import com.facebook.react.uimanager.events.Event;

/**
 * {@code onPictureDragEnd}: the picture came to rest after the viewer dragged it. The frame is in
 * the view's coordinates, in density-independent pixels.
 */
final class PictureDragEndEvent extends Event<PictureDragEndEvent> {
    static final String EVENT_NAME = "topPictureDragEnd";

    private final float x;
    private final float y;
    private final float width;
    private final float height;

    PictureDragEndEvent(int surfaceId, int viewTag, float x, float y, float width, float height) {
        super(surfaceId, viewTag);
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
    }

    @Override
    public String getEventName() {
        return EVENT_NAME;
    }

    @Nullable
    @Override
    protected WritableMap getEventData() {
        WritableMap data = Arguments.createMap();
        data.putDouble("x", x);
        data.putDouble("y", y);
        data.putDouble("width", width);
        data.putDouble("height", height);
        return data;
    }
}
