package com.alroy.pointify.community

data class LocalPublicationLink(val id: String, val incarnation: String, val revision: String) {
    fun statusOf(row: OwnPublication, currentRevision: String): PublicationStatus? =
        row.status.takeIf {
            id == row.id && incarnation == row.incarnation && revision == currentRevision
        }
}
