package com.nuvio.app.features.livetv.native.ppcinees

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource

/**
 * The PPCinees CDN gate, applied where it can actually be applied: per request.
 *
 * The portal's master answers with RELATIVE, unsigned segment lines, so a signature glued to the
 * playlist URL is worthless — every segment, key and re-open needs a `wsSecret`/`wsTime` minted for
 * its OWN pathname at the second it is requested (S3). `ResolvingDataSource` is Media3's own hook
 * for exactly that: the wrapper is asked to rewrite each `DataSpec` right before the upstream
 * `DataSource` opens it, which covers the playlist, each segment, each key and the audio track.
 *
 * Only URLs on the CDN's hosts are touched ([PpcineesCdn.signedUrl] answers every other URL
 * unchanged) and the `User-Agent` is added on those same requests only, so an addon's or a
 * server's URL keeps the headers it came with.
 *
 * The rewrite itself is pure `commonMain` code, unit-tested offline; this class is the thin
 * Android/Media3 adapter around it.
 */
@UnstableApi
internal class PpcineesCdnDataSourceFactory(
    private val upstream: DataSource.Factory,
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
) : DataSource.Factory {

    private val delegate: DataSource.Factory by lazy {
        ResolvingDataSource.Factory(upstream) { dataSpec -> rewrite(dataSpec) }
    }

    override fun createDataSource(): DataSource = delegate.createDataSource()

    private fun rewrite(dataSpec: DataSpec): DataSpec {
        val url = dataSpec.uri.toString()
        val signed = PpcineesCdn.signedUrl(url, nowSeconds())
        if (signed == url) return dataSpec
        return dataSpec.buildUpon()
            .setUri(Uri.parse(signed))
            .setHttpRequestHeaders(
                LinkedHashMap(dataSpec.httpRequestHeaders).apply {
                    put("User-Agent", PpcineesCdn.USER_AGENT)
                },
            )
            .build()
    }
}
