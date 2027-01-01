import QtQuick
import QtQuick.Shapes

// A part of a ring that goes round.
Shape {
    id: ring
    property color color: Look.colors.text_primary
    property real line: 3
    preferredRendererType: Shape.CurveRenderer
    ShapePath {
        strokeColor: ring.color
        strokeWidth: ring.line
        fillColor: "transparent"
        capStyle: ShapePath.RoundCap
        PathAngleArc {
            centerX: ring.width / 2
            centerY: ring.height / 2
            radiusX: (ring.width - ring.line) / 2
            radiusY: radiusX
            startAngle: -90
            sweepAngle: 90
        }
    }
    RotationAnimator on rotation { running: ring.visible; from: 0; to: 360; duration: 1000; loops: Animation.Infinite }
}
