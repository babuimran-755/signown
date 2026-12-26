package app.signown.cv

enum class StampShape(val label: String) { ROUND("Round"), RECTANGLE("Rectangle") }

enum class StampColor(val label: String, val rgb: Int) {
    BLUE("Blue", 0x1D3FA8),
    RED("Red", 0xB3261E),
    GREEN("Green", 0x1B6E3C),
    PURPLE("Purple", 0x5B2A86),
    BLACK("Black", 0x1F2937),
}

/** Everything needed to redraw a stamp. The date is not stored: it is the day of each signing. */
data class StampDesign(
    val institution: String = "",
    val holderName: String = "",
    val designation: String = "",
    /** Employee, registration or licence number. */
    val idNumber: String = "",
    val shape: StampShape = StampShape.ROUND,
    val color: StampColor = StampColor.BLUE,
    val showDate: Boolean = true,
) {
    val isComplete: Boolean get() = institution.isNotBlank() && holderName.isNotBlank()

    companion object {
        const val MAX_FIELD_LENGTH = 60
    }
}
