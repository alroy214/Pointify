package com.alroy.pointify

/** Geometry shared by the measured stage layout, scroll position and navigation. */
internal data class StageGeometry(val anchors:List<Int> = listOf(0,0,0,0)) {
    val ready:Boolean get() = anchors.zipWithNext().all { (a,b) -> b>a }
    fun active(position:Int):Int = if(!ready) 0 else anchors.indexOfLast { it<=position+1 }.coerceAtLeast(0)
    fun progress(position:Int):Float {
        val i=active(position)
        if(!ready || i==anchors.lastIndex) return i.toFloat()
        return i+((position-anchors[i]).toFloat()/(anchors[i+1]-anchors[i])).coerceIn(0f,1f)
    }
    companion object {
        fun fromSizes(sizes:List<Int>):StageGeometry {
            require(sizes.size==4)
            return StageGeometry(sizes.runningFold(0){sum,size->sum+size}.dropLast(1))
        }
    }
}
