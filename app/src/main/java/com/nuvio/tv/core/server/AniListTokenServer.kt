package com.nuvio.tv.core.server

import android.content.Context
import android.text.TextUtils
import com.nuvio.tv.R
import com.nuvio.tv.data.anilist.AniListConfig

class AniListTokenServer private constructor(
    private val context: Context,
    private val signInUrl: String,
    private val onToken: (String) -> Unit,
    port: Int
) : PhonePageServer(port, context) {

    override fun page(): Response = html(form(null))

    override fun answer(session: IHTTPSession): Response {
        if (session.method != Method.POST) return page()
        val length = session.headers["content-length"]?.toIntOrNull() ?: 0
        if (length !in 1..MAX_BODY_BYTES) {
            return html(form(R.string.settings_anilist_phone_invalid)).apply { closeConnection(true) }
        }
        runCatching { session.parseBody(HashMap()) }
        @Suppress("DEPRECATION")
        val token = AniListConfig.parseToken(session.parms["token"])
            ?: return html(form(R.string.settings_anilist_phone_invalid))
        onToken(token)
        return html("<p>${text(R.string.settings_anilist_phone_sent)}</p>")
    }

    private fun text(res: Int): String = TextUtils.htmlEncode(context.getString(res))

    private fun form(message: Int?): String = """
${message?.let { "<p class=\"error\">${text(it)}</p>" }.orEmpty()}
<p>1. ${text(R.string.settings_anilist_phone_step_sign_in)}</p>
<a href="${TextUtils.htmlEncode(signInUrl)}" target="_blank" rel="noopener noreferrer">${text(R.string.settings_anilist_phone_open)}</a>
<p>2. ${text(R.string.settings_anilist_phone_step_paste)}</p>
<form method="post" action="/token"><textarea name="token" rows="5" autocomplete="off" autocapitalize="off" spellcheck="false"></textarea>
<button type="submit">${text(R.string.settings_anilist_phone_connect)}</button></form>"""

    private fun html(body: String): Response = newFixedLengthResponse(
        Response.Status.OK,
        "text/html; charset=utf-8",
        """<!DOCTYPE html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>AniList</title>
<style>body{font-family:sans-serif;background:#0e1218;color:#fff;margin:24px;font-size:17px;line-height:1.4}
a,textarea,button{display:block;box-sizing:border-box;width:100%;font-size:18px;padding:14px;margin-top:12px;border-radius:8px;border:0}
a,button{background:#02a9ff;color:#06121b;font-weight:600;text-align:center;text-decoration:none}
p{margin:24px 0 0}.error{color:#ff8a80}</style></head>
<body><h2>AniList</h2>$body</body></html>"""
    ).apply { addHeader("Cache-Control", "no-store") }

    companion object {
        private const val MAX_BODY_BYTES = 8_000

        fun start(context: Context, signInUrl: String, onToken: (String) -> Unit): AniListTokenServer? {
            for (port in 8140 until 8150) {
                val server = AniListTokenServer(context, signInUrl, onToken, port)
                if (runCatching { server.start(SOCKET_READ_TIMEOUT, false) }.isSuccess) return server
            }
            return null
        }
    }
}
