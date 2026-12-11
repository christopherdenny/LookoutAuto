package org.applebush.lookout.data

import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/** Subset of the Frigate HTTP API this app uses. Paths are relative to the server base URL. */
interface FrigateApi {

    @GET("api/stats")
    suspend fun stats(): Stats

    /**
     * reviewed = 0 → only items not yet reviewed; 1 → everything.
     * cameras / labels are comma-separated, or "all".
     */
    @GET("api/review")
    suspend fun reviews(
        @Query("severity") severity: String? = null,
        @Query("reviewed") reviewed: Int = 0,
        @Query("cameras") cameras: String = "all",
        @Query("after") after: Double? = null,
        @Query("limit") limit: Int = 100,
    ): List<ReviewItem>

    @GET("api/review/{id}")
    suspend fun review(@Path("id") id: String): ReviewItem

    @POST("api/reviews/viewed")
    suspend fun markReviewed(@Body body: ReviewedBody)

    /** Frigate's proxy to go2rtc: every restream, including ones that aren't Frigate cameras. */
    @GET("api/go2rtc/streams")
    suspend fun go2rtcStreams(): Map<String, kotlinx.serialization.json.JsonElement>

    @GET("api/events/{id}")
    suspend fun event(@Path("id") id: String): FrigateEvent

    @GET("api/events")
    suspend fun events(
        @Query("cameras") cameras: String = "all",
        @Query("labels") labels: String = "all",
        @Query("limit") limit: Int = 50,
        @Query("include_thumbnails") includeThumbnails: Int = 0,
    ): List<FrigateEvent>
}
