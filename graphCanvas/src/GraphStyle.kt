package com.dallay.onyx.graphcanvas

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Everything the canvas draws with, supplied by the caller.
 *
 * The canvas owns no colour, no type style and no vocabulary: [colorOf] is the caller's function
 * from a node's style key to its colour, and the rest are the roles the drawing needs — an edge and
 * a raised edge, the focused node, the hollow placeholder, the rings, the label, the chip and the
 * hover card. A caller that wants a different look supplies a different value; nothing here has to
 * change.
 */
@Immutable
class GraphStyle(
    /** The colour behind the drawing: node rims and chip bodies mask the lines with it. */
    val background: Color,
    /** The colour of a node's style key, as the caller decides it. */
    val colorOf: (styleKey: String) -> Color,
    /** A quiet edge. */
    val edge: Color,
    /** An edge touching the node under the pointer. */
    val edgeRaised: Color,
    /** The node the picture is centred on. */
    val focusNode: Color,
    /** A placeholder node's outline. */
    val placeholderNode: Color,
    /** The ring around the focused node and around the node under the pointer. */
    val nodeRing: Color,
    /** The ring around the canvas, and around a focused label, while the keyboard is on it. */
    val focusRing: Color,
    /** A label's words. */
    val label: Color,
    /** A label's words while its node is the one under the pointer. */
    val labelRaised: Color,
    /** The background of a label under the pointer or the keyboard. */
    val labelHover: Color,
    /** A predicate chip's words. */
    val chipText: Color,
    /** A predicate chip's words while its edge is raised. */
    val chipTextRaised: Color,
    /** The hover card and tooltip panel. */
    val cardSurface: Color,
    /** Its outline. */
    val cardBorder: Color,
    /** Its title, and a tooltip's words. */
    val cardTitle: Color,
    /** Its second line. */
    val cardDetail: Color,
    /** A node label's type. */
    val labelStyle: TextStyle,
    /** A predicate chip's and a tooltip's type. */
    val chipStyle: TextStyle,
    /** The hover card's title. */
    val cardTitleStyle: TextStyle,
    /** The hover card's second line, and a tooltip's type. */
    val cardDetailStyle: TextStyle,
    /** The corner of a node label. */
    val labelRadius: Dp = 4.dp,
    /** The corner of the hover card and of a tooltip. */
    val panelRadius: Dp = 6.dp,
)
