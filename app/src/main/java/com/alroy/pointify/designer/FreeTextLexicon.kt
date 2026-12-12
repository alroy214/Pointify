package com.alroy.pointify.designer

internal object FreeTextLexicon {
    val shapes = mapOf(
        "Arrow" to "plain arrow|ordinary arrow|diagonal pointer|arrow|flecha|חץ",
        "ClassicArrow" to
            "classic arrow|old fashioned arrow|retro arrow|traditional arrow|flecha clásica|flecha clasica|חץ קלאסי",
        "SlimArrow" to
            "thin arrow|slim arrow|narrow arrow|skinny arrow|slender arrow|flecha fina|" +
            "flecha delgada|flecha estrecha|חץ דק|חץ צר",
        "LinkHand" to
            "link hand|pointing hand|pointing glove|extended index finger|mano de enlace|mano enlace|יד קישור",
        "TextBeam" to
            "i beam|i-beam|text beam|text cursor|typing caret|cursor de texto|barra de texto|cuadro de texto|סמן טקסט",
        "Dot" to "dot|solid circle|filled disc|bullet cursor|punto|נקודה",
        "Diamond" to "diamond|rhombus|lozenge|rotated square|rombo|יהלום|מעוין",
        "Ring" to
            "hollow circle|empty ring|hollow ring|ring|donut|annulus|" +
            "círculo hueco|circulo hueco|anillo|טבעת|עיגול חלול",
        "Cross" to "crosshair|cross hair|cross|reticle|cruz|cruceta|כוונת|צלב",
        "Triangle" to "triangle|triangular|wedge|triángulo|triangulo|משולש",
        "ModernDex" to
            "modern dex arrow|samsung dex arrow|dex shape|dex arrow|samsung desktop arrow|חץ סמסונג"
    )
    val colors = mapOf(
        "FF0000" to "red|scarlet|rojo|roja|אדום|אדומה",
        "00FF00" to "bright green|green|lime|verde|ירוק|ירוקה",
        "0000FF" to "blue|azure|azul|כחול|כחולה",
        "FFFFFF" to "snow white|snow-white|white|blanco|blanca|לבן|לבנה",
        "000000" to "black|ebony|negro|negra|שחור|שחורה",
        "FFFF00" to "yellow|amarillo|amarilla|צהוב|צהובה",
        "FFD700" to "gold|golden|dorado|זהב",
        "FFBF00" to "amber|ámbar|ענבר",
        "FF00FF" to "magenta|fuchsia|fucsia",
        "00FFFF" to "cyan|aqua|cian",
        "40E0D0" to "turquoise|turquesa|טורקיז",
        "000080" to "navy blue|navy|azul marino",
        "191970" to "midnight-blue|midnight blue",
        "00008B" to "dark blue|dark-blue",
        "B7410E" to "rust-orange|rust orange",
        "FFA500" to "orange|naranja|כתום",
        "8B5CF6" to "purple|violet|lavender|violeta|morado|סגול|סגולה",
        "808080" to "gray|grey|gris|אפור",
        "404040" to "dark gray|dark grey|gris oscuro|אפור כהה",
        "FF69B4" to "pink|rose|rosa|ורוד",
        "FFFFF0" to "ivory|marfil|שנהב",
        "212121" to "dark outline|dark border"
    )
    val anchors = listOf(
        "Arrow",
        "ClassicArrow",
        "SlimArrow",
        "LinkHand",
        "TextBeam",
        "Dot",
        "Diamond",
        "Ring",
        "Cross",
        "Triangle",
        "ModernDex"
    )
}
