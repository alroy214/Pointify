package com.alroy.pointify.community.firebase

internal class ExpertVisibilityCommand private constructor(
    private val job: ExpertRecipeJob,
    private val hidden: Boolean
) {
    val path: String get() = "jobs/${job.id}/${if (hidden) "hide" else "republish"}"

    fun confirm(status: String, id: String): ExpertRecipeJob {
        val expectedStatus = if (hidden) "hidden" else "published"
        require(id == job.publicId && status == expectedStatus)
        return job.copy(status = status)
    }

    companion object {
        private val receipt = Regex("[0-9a-f]{64}")

        fun from(job: ExpertRecipeJob, hidden: Boolean): ExpertVisibilityCommand {
            require(job.individualVisibilityEnabled)
            require(receipt.matches(job.id) && job.publicId?.let(receipt::matches) == true)
            val expectedStatus = if (hidden) "published" else "hidden"
            require(job.status == expectedStatus)
            return ExpertVisibilityCommand(job, hidden)
        }
    }
}
