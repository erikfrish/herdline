package io.github.erikfrish.herdline.ui;

import androidx.compose.foundation.gestures.AnchoredDraggableState;
import androidx.compose.material3.DrawerState;
import androidx.compose.material3.DrawerValue;

/**
 * The drag state behind a Material drawer, so the edge swipe can move the drawer with the finger and settle it by
 * speed. Material keeps it internal to Kotlin; it is public to Java, and R8 renames this call with the library.
 */
final class DrawerDrag {
    private DrawerDrag() {}

    static AnchoredDraggableState<DrawerValue> of(DrawerState drawer) {
        return drawer.getAnchoredDraggableState$material3();
    }
}
