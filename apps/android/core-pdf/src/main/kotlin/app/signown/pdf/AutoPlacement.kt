package app.signown.pdf

enum class ElementKind { SIGNATURE, STAMP, APPROVAL, QR }

/** Chooses a sensible starting place and size for everything the signer wants on the page. */
object AutoPlacement {
    private const val STAMP_WIDTH = 0.16f
    private const val QR_WIDTH = 0.13f

    /** @param imageAspects width / height of each element's image; elements left out are not placed. */
    fun arrange(
        inspection: PdfInspection,
        imageAspects: Map<ElementKind, Float>,
    ): Map<ElementKind, NormalizedPlacement> {
        val lastPage = inspection.pageAspects.lastIndex
        if (lastPage < 0) return emptyMap()

        val signatureArea = inspection.spots.firstOrNull { it.kind == SpotKind.SIGNATURE }?.placement
            ?: inspection.blankArea
            ?: NormalizedPlacement(lastPage, left = 0.66f, top = 0.88f, width = 0.24f, height = 0.05f)
        val stampSpot = inspection.spots.firstOrNull { it.kind == SpotKind.STAMP }?.placement

        fun place(kind: ElementKind, area: NormalizedPlacement): NormalizedPlacement {
            val ratio = PlacementMath.normalizedRatio(
                imageAspects.getValue(kind),
                inspection.pageAspects[area.pageIndex],
            )
            return PlacementMath.fitInside(area, ratio)
        }

        val aspect = inspection.pageAspects[signatureArea.pageIndex]
        val signatureBottom = signatureArea.top + signatureArea.height
        return imageAspects.keys.associateWith { kind ->
            when (kind) {
                ElementKind.SIGNATURE -> place(kind, signatureArea)
                ElementKind.STAMP -> place(kind, stampSpot ?: besideSignature(signatureArea, aspect))
                ElementKind.APPROVAL -> {
                    val height = 0.06f
                    place(kind, signatureArea.copy(top = signatureArea.top - height - 0.005f, height = height))
                }
                ElementKind.QR -> {
                    // Leave room under the code for its caption.
                    val height = QR_WIDTH * aspect
                    val left = if (signatureArea.left > 0.3f) 0.05f else 0.95f - QR_WIDTH
                    val top = (signatureBottom - height).coerceIn(0f, 0.97f - height)
                    place(kind, NormalizedPlacement(signatureArea.pageIndex, left, top, QR_WIDTH, height))
                }
            }
        }
    }

    /** Next to the signature, on whichever side has room. */
    private fun besideSignature(signature: NormalizedPlacement, pageAspect: Float): NormalizedPlacement {
        val height = STAMP_WIDTH * pageAspect
        val leftSide = signature.left - STAMP_WIDTH - 0.01f
        return NormalizedPlacement(
            pageIndex = signature.pageIndex,
            left = if (leftSide >= 0.02f) leftSide else signature.left + signature.width + 0.01f,
            top = signature.top + signature.height - height,
            width = STAMP_WIDTH,
            height = height,
        )
    }
}
