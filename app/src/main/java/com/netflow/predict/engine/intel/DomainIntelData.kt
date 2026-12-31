package com.netflow.predict.engine.intel

import com.netflow.predict.engine.intel.DomainCategory.ADVERTISING
import com.netflow.predict.engine.intel.DomainCategory.AI
import com.netflow.predict.engine.intel.DomainCategory.ANALYTICS
import com.netflow.predict.engine.intel.DomainCategory.CDN
import com.netflow.predict.engine.intel.DomainCategory.CLOUD
import com.netflow.predict.engine.intel.DomainCategory.DNS
import com.netflow.predict.engine.intel.DomainCategory.PLATFORM
import com.netflow.predict.engine.intel.DomainCategory.SOCIAL

// ═════════════════════════════════════════════════════════════════════════════
//  Curated domain catalogue for DomainIntel.
//
//  Only domains whose operator and purpose are well documented are listed: an
//  unknown domain stays UNKNOWN rather than being guessed. Longer suffixes
//  override shorter ones (e.g. "tracking.miui.com" ANALYTICS inside "miui.com"
//  PLATFORM), so a broad entry may be refined by a narrower one.
// ═════════════════════════════════════════════════════════════════════════════

internal object DomainIntelData {

    /** Hostname suffixes. */
    fun entries(): List<IntelEntry> = Builder().apply {
        advertising()
        analytics()
        ai()
        platform()
        social()
        cdn()
        cloud()
        dnsHosts()
    }.entries

    /** IPv4 / IPv6 addresses and CIDR prefixes of public DNS resolvers. */
    fun addresses(): List<IntelEntry> = Builder().apply { dnsAddresses() }.entries

    /** Collects entries through a category → organisation → service DSL. */
    private class Builder {
        val entries = ArrayList<IntelEntry>(1_024)

        fun category(category: DomainCategory, block: CategoryScope.() -> Unit) = CategoryScope(category).block()

        inner class CategoryScope(private val category: DomainCategory) {
            fun org(organization: String, block: OrganizationScope.() -> Unit) = OrganizationScope(organization).block()

            inner class OrganizationScope(private val organization: String) {
                /** Registers [keys] (hostname suffixes, IP addresses or CIDR prefixes) for one service. */
                fun service(name: String, vararg keys: String) {
                    val info = DomainIntelInfo(category = category, organization = organization, service = name)
                    keys.forEach { entries.add(IntelEntry(it, info)) }
                }
            }
        }
    }

    // ── Advertising ─────────────────────────────────────────────────────────

    private fun Builder.advertising() = category(ADVERTISING) {
        org("Google") {
            service("DoubleClick", "doubleclick.net", "2mdn.net")
            service("AdSense / AdMob", "googlesyndication.com")
            service("Google Ads", "googleadservices.com", "adservice.google.com")
            service("Google Publisher Tag", "googletagservices.com")
            service("AdMob", "admob.com")
            service("Google IMA SDK", "imasdk.googleapis.com")
        }
        org("Meta") {
            service("Meta Audience Network", "an.facebook.com")
            service("Meta Pixel", "connect.facebook.net", "pixel.facebook.com")
        }
        org("AppLovin") {
            service("AppLovin", "applovin.com", "applvn.com")
            service("MoPub", "mopub.com")
        }
        org("Unity") {
            service("Unity Ads", "unityads.unity3d.com")
            service("ironSource", "ironsrc.com", "ironsrc.net", "supersonicads.com")
        }
        org("Tapjoy") { service("Tapjoy", "tapjoy.com", "tapjoyads.com") }
        org("Liftoff") {
            service("Vungle", "vungle.com")
            service("Liftoff", "liftoff.io")
        }
        org("Chartboost") { service("Chartboost", "chartboost.com") }
        org("InMobi") { service("InMobi", "inmobi.com", "inmobicdn.net") }
        org("Mintegral") { service("Mintegral", "mintegral.com", "mintegral.net", "rayjump.com") }
        org("Mobvista") { service("Mobvista", "mobvista.com") }
        org("ByteDance") {
            service("Pangle", "pangle.io", "pangleglobal.com", "pangolin-sdk-toutiao.com")
            service("TikTok Pixel", "analytics.tiktok.com")
        }
        org("Moloco") { service("Moloco", "moloco.com") }
        org("Criteo") { service("Criteo", "criteo.com", "criteo.net") }
        org("Taboola") { service("Taboola", "taboola.com") }
        org("Outbrain") { service("Outbrain", "outbrain.com", "outbrainimg.com") }
        org("Amazon") { service("Amazon Ads", "amazon-adsystem.com") }
        org("Microsoft") {
            service("Microsoft Advertising (UET)", "bat.bing.com")
            service("Xandr (AppNexus)", "adnxs.com")
        }
        org("Yandex") { service("Yandex Ads", "an.yandex.ru", "yabs.yandex.ru", "adfox.ru", "yandexadexchange.net") }
        org("Xiaomi") { service("Xiaomi Ads", "ad.xiaomi.com", "ad.intl.xiaomi.com") }
        org("Samsung") { service("Samsung Ads", "samsungads.com", "samsungadhub.com") }
        org("Huawei") {
            service("Huawei Ads", "adx-dra.op.hicloud.com", "adx-dre.op.hicloud.com", "adx-drru.op.hicloud.com")
        }
        org("Smaato") { service("Smaato", "smaato.net", "smaato.com") }
        org("PubMatic") { service("PubMatic", "pubmatic.com") }
        org("Magnite") {
            service("Magnite (Rubicon Project)", "rubiconproject.com")
            service("SpotX", "spotxchange.com")
        }
        org("OpenX") { service("OpenX", "openx.net") }
        org("Index Exchange") { service("Index Exchange", "casalemedia.com", "indexww.com") }
        org("The Trade Desk") { service("The Trade Desk", "adsrvr.org") }
        org("Integral Ad Science") { service("IAS", "adsafeprotected.com") }
        org("DoubleVerify") { service("DoubleVerify", "doubleverify.com") }
        org("Oracle") { service("Moat", "moatads.com") }
        org("Digital Turbine") {
            service("AdColony", "adcolony.com")
            service("Fyber", "fyber.com")
        }
        org("Start.io") { service("Start.io", "startappservice.com") }
        org("Adform") { service("Adform", "adform.net") }
        org("Equativ") { service("Smart AdServer", "smartadserver.com") }
        org("Teads") { service("Teads", "teads.tv") }
        org("Media.net") { service("Media.net", "media.net") }
        org("BidSwitch") { service("BidSwitch", "bidswitch.net") }
        org("TripleLift") { service("TripleLift", "3lift.com") }
        org("Sharethrough") { service("Sharethrough", "sharethrough.com") }
        org("AdRoll") { service("AdRoll", "adroll.com") }
        org("Quantcast") { service("Quantcast", "quantserve.com") }
        org("Yahoo") { service("Yahoo Advertising", "advertising.com") }
        org("X") { service("X Ads", "ads-twitter.com") }
        org("LinkedIn") { service("LinkedIn Insight Tag", "px.ads.linkedin.com", "snap.licdn.com") }
        org("Pinterest") { service("Pinterest Tag", "ct.pinterest.com") }
        org("Snap") { service("Snap Pixel", "tr.snapchat.com") }
        org("Adobe") { service("Adobe Advertising", "everesttech.net") }
        org("Lotame") { service("Lotame", "crwdcntrl.net") }
        org("BidMachine") { service("BidMachine", "bidmachine.io") }
        org("Verve Group") { service("PubNative", "pubnative.net") }
        org("AdsWizz") { service("AdsWizz", "adswizz.com") }
    }

    // ── Analytics, telemetry, crash reporting, attribution ──────────────────

    private fun Builder.analytics() = category(ANALYTICS) {
        org("Google") {
            service("Google Analytics for Firebase", "app-measurement.com")
            service("Google Analytics", "google-analytics.com", "analytics.google.com")
            service("Google Tag Manager", "googletagmanager.com")
            service("Google Optimize", "googleoptimize.com")
            service("Firebase Crashlytics", "crashlytics.com", "crashlyticsreports-pa.googleapis.com")
            service("Firebase logging", "firebaselogging-pa.googleapis.com", "firebaselogging.googleapis.com")
            service("Google client-side instrumentation", "csi.gstatic.com")
        }
        org("Meta") { service("Facebook Analytics", "analytics.facebook.com") }
        org("Sentry") { service("Sentry", "sentry.io", "sentry-cdn.com") }
        org("SmartBear") { service("Bugsnag", "bugsnag.com") }
        org("Instabug") { service("Instabug", "instabug.com") }
        org("Datadog") {
            service(
                "Datadog",
                "datadoghq.com", "datadoghq.eu", "ddog-gov.com", "datadoghq-browser-agent.com",
                "browser-intake-datadoghq.com", "browser-intake-datadoghq.eu", "browser-intake-us3-datadoghq.com",
                "browser-intake-us5-datadoghq.com", "browser-intake-ap1-datadoghq.com",
            )
        }
        org("New Relic") { service("New Relic", "newrelic.com", "nr-data.net") }
        org("Cisco") { service("AppDynamics", "appdynamics.com", "eum-appdynamics.com") }
        org("Embrace") { service("Embrace", "embrace.io", "emb-api.com") }
        org("Amplitude") { service("Amplitude", "amplitude.com") }
        org("Mixpanel") { service("Mixpanel", "mixpanel.com", "mxpnl.com") }
        org("Twilio") { service("Segment", "segment.io", "segment.com") }
        org("mParticle") { service("mParticle", "mparticle.com") }
        org("Braze") { service("Braze", "braze.com", "braze.eu", "appboy.com") }
        org("CleverTap") {
            service("CleverTap", "clevertap.com", "clevertap-prod.com", "wzrkt.com")
            service("Leanplum", "leanplum.com")
        }
        org("OneSignal") { service("OneSignal", "onesignal.com") }
        org("Adjust") { service("Adjust", "adjust.com", "adjust.io", "adj.st", "adjust.net.in", "adjust.world") }
        org("AppsFlyer") { service("AppsFlyer", "appsflyer.com", "appsflyersdk.com", "onelink.me") }
        org("Branch") { service("Branch", "branch.io", "app.link", "bnc.lt") }
        org("Kochava") { service("Kochava", "kochava.com") }
        org("Singular") { service("Singular", "singular.net", "sng.link") }
        org("Airship") { service("Airship", "urbanairship.com", "asnapieu.com") }
        org("Tenjin") { service("Tenjin", "tenjin.io", "tenjin.com") }
        org("Airbridge") { service("Airbridge", "airbridge.io") }
        org("Heap") { service("Heap", "heapanalytics.com") }
        org("Hotjar") { service("Hotjar", "hotjar.com", "hotjar.io") }
        org("FullStory") { service("FullStory", "fullstory.com") }
        org("Smartlook") { service("Smartlook", "smartlook.com", "smartlook.cloud") }
        org("UXCam") { service("UXCam", "uxcam.com") }
        org("LogRocket") { service("LogRocket", "logrocket.com", "logrocket.io", "lr-ingest.io") }
        org("Microsoft") {
            service("Microsoft Clarity", "clarity.ms")
            service("Microsoft telemetry", "events.data.microsoft.com", "vortex.data.microsoft.com")
            service("Visual Studio App Center", "in.appcenter.ms")
        }
        org("Yandex") {
            service("Yandex Metrica", "mc.yandex.ru", "mc.yandex.com")
            service(
                "Yandex AppMetrica",
                "appmetrica.yandex.net", "appmetrica.yandex.ru", "appmetrica.yandex.com",
                "startup.mobile.yandex.net",
            )
        }
        org("Alibaba") { service("Umeng", "umeng.com", "umengcloud.com") }
        org("Tencent") { service("Bugly", "bugly.qq.com") }
        org("TalkingData") { service("TalkingData", "talkingdata.com", "talkingdata.net") }
        org("Aurora Mobile") { service("JPush (JIGUANG)", "jpush.cn", "jpush.io", "jiguang.cn") }
        org("GeTui") { service("GeTui", "getui.com", "getui.net", "igexin.com") }
        org("Huawei") {
            service(
                "Huawei HiAnalytics",
                "metrics.data.hicloud.com", "metrics1.data.hicloud.com", "metrics2.data.hicloud.com",
                "metrics3.data.hicloud.com", "metrics4.data.hicloud.com", "metrics5.data.hicloud.com",
                "logservice.hicloud.com", "logservice1.hicloud.com",
            )
        }
        org("Samsung") { service("Samsung Analytics", "di.atlas.samsung.com") }
        org("Xiaomi") {
            service(
                "Xiaomi telemetry",
                "mistat.xiaomi.com", "mistat.intl.xiaomi.com", "mistat.india.xiaomi.com", "mistat.rus.xiaomi.com",
                "tracking.miui.com", "tracking.intl.miui.com", "tracking.india.miui.com", "tracking.rus.miui.com",
            )
        }
        org("OnePlus") { service("OnePlus telemetry", "open.oneplus.net") }
        org("Flurry") { service("Flurry Analytics", "flurry.com") }
        org("Countly") { service("Countly", "count.ly") }
        org("Upland") { service("Localytics", "localytics.com") }
        org("MoEngage") { service("MoEngage", "moengage.com") }
        org("WebEngage") { service("WebEngage", "webengage.com") }
        org("Pushwoosh") { service("Pushwoosh", "pushwoosh.com") }
        org("Comscore") { service("Comscore", "scorecardresearch.com") }
        org("Chartbeat") { service("Chartbeat", "chartbeat.com", "chartbeat.net") }
        org("Adobe") {
            service("Adobe Analytics", "omtrdc.net", "2o7.net")
            service("Adobe Experience Cloud ID", "demdex.net")
        }
        org("Tealium") { service("Tealium", "tealiumiq.com", "tiqcdn.com") }
        org("Optimizely") { service("Optimizely", "optimizely.com") }
        org("Mouseflow") { service("Mouseflow", "mouseflow.com") }
        org("Crazy Egg") { service("Crazy Egg", "crazyegg.com") }
        org("Quantum Metric") { service("Quantum Metric", "quantummetric.com") }
        org("Contentsquare") { service("Contentsquare", "contentsquare.net") }
        org("Pendo") { service("Pendo", "pendo.io") }
        org("StatCounter") { service("StatCounter", "statcounter.com") }
        org("Matomo") { service("Matomo Cloud", "matomo.cloud") }
        org("Plausible") { service("Plausible Analytics", "plausible.io") }
        org("Cloudflare") { service("Cloudflare Web Analytics", "cloudflareinsights.com") }
        org("Unity") { service("Unity Analytics", "cdp.cloud.unity3d.com", "perf-events.cloud.unity3d.com") }
        org("Automattic") { service("WordPress.com Stats", "stats.wp.com", "pixel.wp.com") }
    }

    // ── Generative AI ───────────────────────────────────────────────────────

    private val vertexAiRegions = listOf(
        "us-central1", "us-east1", "us-east4", "us-east5", "us-south1", "us-west1", "us-west2", "us-west3",
        "us-west4", "northamerica-northeast1", "northamerica-northeast2", "southamerica-east1",
        "southamerica-west1", "europe-west1", "europe-west2", "europe-west3", "europe-west4", "europe-west6",
        "europe-west8", "europe-west9", "europe-west12", "europe-north1", "europe-central2", "europe-southwest1",
        "asia-east1", "asia-east2", "asia-northeast1", "asia-northeast2", "asia-northeast3", "asia-south1",
        "asia-southeast1", "asia-southeast2", "australia-southeast1", "australia-southeast2", "me-central1",
        "me-central2", "me-west1", "africa-south1",
    )

    private fun Builder.ai() = category(AI) {
        org("OpenAI") {
            service("OpenAI", "openai.com")
            service("OpenAI API", "api.openai.com")
            service("ChatGPT", "chatgpt.com", "chat.openai.com", "oaiusercontent.com")
            service("Sora", "sora.com")
        }
        org("Anthropic") {
            service("Anthropic", "anthropic.com")
            service("Claude API", "api.anthropic.com")
            service("Claude", "claude.ai")
        }
        org("Google") {
            service("Gemini", "gemini.google.com", "bard.google.com")
            service("Gemini API", "generativelanguage.googleapis.com")
            service("Firebase AI Logic (Gemini)", "firebasevertexai.googleapis.com")
            service("Google AI Studio", "aistudio.google.com")
            service("NotebookLM", "notebooklm.google.com")
            service("Google Labs", "labs.google")
            service(
                "Vertex AI",
                "aiplatform.googleapis.com",
                *vertexAiRegions.map { "$it-aiplatform.googleapis.com" }.toTypedArray(),
            )
        }
        org("Microsoft") {
            service("Microsoft Copilot", "copilot.microsoft.com", "sydney.bing.com")
            service("Microsoft 365 Copilot", "copilot.cloud.microsoft")
            service("Azure OpenAI Service", "openai.azure.com")
            service("Azure AI services", "cognitiveservices.azure.com", "inference.ai.azure.com")
        }
        org("GitHub") { service("GitHub Copilot", "githubcopilot.com", "copilot-proxy.githubusercontent.com") }
        org("Mistral AI") { service("Mistral AI", "mistral.ai") }
        org("Cohere") { service("Cohere", "cohere.ai", "cohere.com") }
        org("Perplexity") { service("Perplexity", "perplexity.ai") }
        org("DeepSeek") { service("DeepSeek", "deepseek.com") }
        org("xAI") {
            service("xAI API", "x.ai")
            service("Grok", "grok.com")
        }
        org("Groq") { service("Groq", "groq.com") }
        org("Together AI") { service("Together AI", "together.ai", "together.xyz") }
        org("Fireworks AI") { service("Fireworks AI", "fireworks.ai") }
        org("Replicate") { service("Replicate", "replicate.com", "replicate.delivery") }
        org("Hugging Face") { service("Hugging Face", "huggingface.co", "hf.co", "endpoints.huggingface.cloud") }
        org("OpenRouter") { service("OpenRouter", "openrouter.ai") }
        org("Quora") { service("Poe", "poe.com") }
        org("Character.AI") { service("Character.AI", "character.ai") }
        org("ElevenLabs") { service("ElevenLabs", "elevenlabs.io") }
        org("Stability AI") { service("Stability AI", "stability.ai") }
        org("Midjourney") { service("Midjourney", "midjourney.com") }
        org("Meta") { service("Meta AI", "meta.ai") }
        org("Alibaba") {
            service("DashScope (Qwen)", "dashscope.aliyuncs.com", "dashscope-intl.aliyuncs.com")
            service("Qwen", "qwen.ai", "tongyi.aliyun.com")
        }
        org("Baidu") {
            service("ERNIE Bot", "yiyan.baidu.com")
            service("Baidu AI Cloud (Qianfan)", "qianfan.baidubce.com", "aip.baidubce.com")
        }
        org("Moonshot AI") { service("Kimi", "moonshot.cn", "moonshot.ai") }
        org("Zhipu AI") { service("GLM", "bigmodel.cn", "chatglm.cn", "z.ai") }
        org("MiniMax") { service("MiniMax", "minimax.chat", "minimaxi.com", "minimax.io") }
        org("ByteDance") { service("Doubao", "doubao.com") }
        org("Tencent") { service("Hunyuan", "hunyuan.tencent.com", "yuanbao.tencent.com") }
        org("iFlytek") { service("Spark", "xinghuo.xfyun.cn") }
        org("Inflection AI") { service("Pi", "pi.ai") }
        org("AI21 Labs") { service("AI21", "ai21.com") }
        org("Runway") { service("Runway", "runwayml.com") }
        org("Suno") { service("Suno", "suno.com", "suno.ai") }
        org("Luma AI") { service("Luma AI", "lumalabs.ai") }
        org("Ideogram") { service("Ideogram", "ideogram.ai") }
        org("Leonardo.Ai") { service("Leonardo.Ai", "leonardo.ai") }
        org("Cerebras") { service("Cerebras Inference", "cerebras.ai") }
        org("SambaNova") { service("SambaNova Cloud", "sambanova.ai") }
        org("DeepInfra") { service("DeepInfra", "deepinfra.com") }
    }

    // ── OS and vendor platform services ─────────────────────────────────────

    private fun Builder.platform() = category(PLATFORM) {
        org("Google") {
            service("Google Play services", "android.googleapis.com", "android.clients.google.com")
            service("Google Play", "play.googleapis.com", "play-fe.googleapis.com", "play.google.com")
            service(
                "Firebase Cloud Messaging",
                "mtalk.google.com", "mtalk4.google.com", "alt1-mtalk.google.com", "alt2-mtalk.google.com",
                "alt3-mtalk.google.com", "alt4-mtalk.google.com", "alt5-mtalk.google.com", "alt6-mtalk.google.com",
                "alt7-mtalk.google.com", "alt8-mtalk.google.com", "fcm.googleapis.com",
                "fcmregistrations.googleapis.com",
            )
            service("Firebase Installations", "firebaseinstallations.googleapis.com")
            service("Firebase Remote Config", "firebaseremoteconfig.googleapis.com")
            service(
                "Connectivity check",
                "connectivitycheck.gstatic.com", "connectivitycheck.android.com", "clients3.google.com",
            )
            service(
                "Network time",
                "time.android.com", "time.google.com", "time1.google.com", "time2.google.com", "time3.google.com",
                "time4.google.com",
            )
            service("Google software updates", "update.googleapis.com", "dl.google.com")
            service(
                "Google Safe Browsing",
                "safebrowsing.googleapis.com", "safebrowsing.google.com", "sb-ssl.google.com",
            )
            service("Google Account", "accounts.google.com", "oauth2.googleapis.com")
            service("Google APIs", "www.googleapis.com")
            service(
                "Chrome services",
                "clientservices.googleapis.com", "content-autofill.googleapis.com",
                "optimizationguide-pa.googleapis.com",
            )
            service("Google Trust Services", "pki.goog")
        }
        org("Internet Security Research Group") { service("Let's Encrypt", "lencr.org") }
        org("DigiCert") { service("Certificate status (OCSP)", "ocsp.digicert.com") }
        org("Sectigo") { service("Certificate status (OCSP)", "ocsp.sectigo.com") }
        org("GlobalSign") { service("Certificate status (OCSP)", "ocsp.globalsign.com") }
        org("Apple") {
            service("Apple services", "apple.com")
            service("iCloud", "icloud.com", "apple-cloudkit.com")
            service("Apple Push Notification service", "push.apple.com")
        }
        org("Samsung") {
            service("Galaxy Store", "samsungapps.com")
            service("Samsung Cloud", "samsungcloud.com")
            service("Samsung account & push", "samsungosp.com")
            service("Samsung device management", "samsungdm.com")
            service("Samsung software updates", "ospserver.net")
            service("Samsung Knox", "samsungknox.com")
        }
        org("Xiaomi") {
            service("MIUI services", "miui.com")
            service("Xiaomi services", "xiaomi.net")
            service("Mi Account", "account.xiaomi.com")
            service("Xiaomi Push", "xmpush.xiaomi.com", "xmpush.global.xiaomi.com")
        }
        org("Huawei") { service("Huawei Mobile Services", "hicloud.com", "dbankcloud.com", "dbankcloud.cn") }
        org("Mozilla") { service("Firefox captive portal check", "detectportal.firefox.com") }
        org("NTP Pool Project") { service("NTP Pool", "pool.ntp.org") }
    }

    // ── Social networks ─────────────────────────────────────────────────────

    private fun Builder.social() = category(SOCIAL) {
        org("Meta") {
            service("Facebook", "facebook.com", "fb.com", "fb.me")
            service("Facebook Graph API", "graph.facebook.com")
            service("Messenger", "messenger.com", "m.me")
            service("Instagram", "instagram.com")
            service("Threads", "threads.net")
            service("WhatsApp", "whatsapp.com", "whatsapp.net", "wa.me")
        }
        org("X") { service("X (Twitter)", "twitter.com", "x.com", "t.co") }
        org("LinkedIn") { service("LinkedIn", "linkedin.com") }
        org("Snap") { service("Snapchat", "snapchat.com") }
        org("ByteDance") { service("TikTok", "tiktok.com", "tiktokv.com", "musical.ly") }
        org("Pinterest") { service("Pinterest", "pinterest.com") }
        org("Reddit") { service("Reddit", "reddit.com", "redd.it") }
        org("Telegram") { service("Telegram", "telegram.org", "telegram.me", "t.me") }
        org("Discord") { service("Discord", "discord.com", "discord.gg", "discordapp.com") }
        org("VK") { service("VK", "vk.com", "vk.me") }
        org("Weibo") { service("Weibo", "weibo.com", "weibo.cn") }
        org("Tencent") { service("WeChat", "wechat.com", "weixin.qq.com") }
        org("Automattic") { service("Tumblr", "tumblr.com") }
        org("Bluesky") { service("Bluesky", "bsky.app", "bsky.social") }
        org("LY Corporation") { service("LINE", "line.me", "line-apps.com") }
        org("Google") {
            service(
                "YouTube",
                "youtube.com", "youtu.be", "youtube-nocookie.com", "youtubei.googleapis.com",
                "youtube.googleapis.com",
            )
        }
        org("Quora") { service("Quora", "quora.com") }
        org("Mastodon") { service("mastodon.social", "mastodon.social") }
        org("Rakuten") { service("Viber", "viber.com") }
        org("Signal") { service("Signal", "signal.org") }
    }

    // ── CDNs and static/media hosts ─────────────────────────────────────────

    private fun Builder.cdn() = category(CDN) {
        org("Akamai") {
            service(
                "Akamai",
                "akamaized.net", "akamaihd.net", "akamai.net", "akamaiedge.net", "edgekey.net", "edgesuite.net",
                "akamaitechnologies.com",
            )
        }
        org("Amazon") {
            service("Amazon CloudFront", "cloudfront.net")
            service("Amazon media", "media-amazon.com", "ssl-images-amazon.com")
        }
        org("Fastly") { service("Fastly", "fastly.net", "fastlylb.net") }
        org("Cloudflare") {
            service("Cloudflare", "cdn.cloudflare.net", "cloudflare-ech.com")
            service("cdnjs", "cdnjs.cloudflare.com")
        }
        org("Google") {
            service("Google static content", "gstatic.com")
            service("Google user content", "googleusercontent.com", "ggpht.com")
            service("YouTube CDN", "googlevideo.com", "ytimg.com")
            service("Google downloads", "gvt1.com")
            service("Google Fonts", "fonts.googleapis.com")
            service("Google Hosted Libraries", "ajax.googleapis.com")
            service("AMP CDN", "cdn.ampproject.org")
        }
        org("Meta") { service("Meta CDN", "fbcdn.net", "fbsbx.com", "cdninstagram.com") }
        org("Microsoft") { service("Azure CDN", "azureedge.net", "azurefd.net", "msecnd.net") }
        org("Apple") { service("Apple CDN", "mzstatic.com", "cdn-apple.com", "aaplimg.com") }
        org("OpenAI") { service("OpenAI static assets", "oaistatic.com") }
        org("X") { service("X media", "twimg.com") }
        org("LinkedIn") { service("LinkedIn media", "licdn.com") }
        org("Snap") { service("Snap CDN", "sc-cdn.net", "sc-static.net") }
        org("ByteDance") { service("TikTok CDN", "tiktokcdn.com", "tiktokcdn-us.com", "ibytedtos.com") }
        org("Pinterest") { service("Pinterest media", "pinimg.com") }
        org("Reddit") { service("Reddit media", "redditmedia.com", "redditstatic.com") }
        org("Discord") { service("Discord media", "discordapp.net") }
        org("VK") { service("VK media", "userapi.com") }
        org("Weibo") { service("Weibo media", "sinaimg.cn") }
        org("LY Corporation") { service("LINE media", "line-scdn.net") }
        org("Huawei") { service("Huawei CDN", "dbankcdn.com") }
        org("Netflix") { service("Netflix CDN", "nflxvideo.net", "nflximg.net", "nflxext.com", "nflxso.net") }
        org("Spotify") { service("Spotify CDN", "scdn.co", "spotifycdn.com") }
        org("Alibaba") { service("Alibaba CDN", "alicdn.com") }
        org("jsDelivr") { service("jsDelivr", "jsdelivr.net") }
        org("unpkg") { service("unpkg", "unpkg.com") }
        org("Edgecast") { service("Edgecast", "edgecastcdn.net") }
        org("Limelight Networks") { service("Limelight", "llnwd.net") }
        org("CDN77") { service("CDN77", "cdn77.org") }
        org("Bunny.net") { service("Bunny CDN", "b-cdn.net") }
        org("KeyCDN") { service("KeyCDN", "kxcdn.com") }
        org("imgix") { service("imgix", "imgix.net") }
        org("Cloudinary") { service("Cloudinary", "cloudinary.com") }
        org("Automattic") {
            service("WordPress.com CDN", "wp.com")
            service("Gravatar", "gravatar.com")
        }
        org("GitHub") { service("GitHub user content", "githubusercontent.com") }
    }

    // ── Generic cloud hosting ───────────────────────────────────────────────

    private fun Builder.cloud() = category(CLOUD) {
        org("Amazon") {
            service("Amazon Web Services", "amazonaws.com", "awsglobalaccelerator.com", "on.aws")
            service("AWS Elastic Beanstalk", "elasticbeanstalk.com")
            service("AWS Amplify Hosting", "amplifyapp.com")
        }
        org("Microsoft") {
            service("Azure App Service", "azurewebsites.net")
            service("Azure", "cloudapp.net", "cloudapp.azure.com", "trafficmanager.net", "azure-api.net")
            service("Azure Storage", "core.windows.net")
            service("Azure Service Bus", "servicebus.windows.net")
            service("Azure SQL Database", "database.windows.net")
            service("Azure Static Web Apps", "azurestaticapps.net")
        }
        org("Google") {
            service("Google App Engine", "appspot.com")
            service("Google Cloud Run", "run.app")
            service("Google Cloud Functions", "cloudfunctions.net")
            service("Google Cloud Storage", "storage.googleapis.com")
            service("Google Compute Engine", "bc.googleusercontent.com")
            service("Firebase Realtime Database", "firebaseio.com", "firebasedatabase.app")
            service("Cloud Storage for Firebase", "firebasestorage.googleapis.com")
            service("Cloud Firestore", "firestore.googleapis.com")
            service("Firebase Hosting", "firebaseapp.com", "web.app")
        }
        org("Salesforce") { service("Heroku", "herokuapp.com", "herokudns.com") }
        org("Vercel") { service("Vercel", "vercel.app", "now.sh") }
        org("Netlify") { service("Netlify", "netlify.app") }
        org("DigitalOcean") { service("DigitalOcean", "digitaloceanspaces.com", "ondigitalocean.app") }
        org("Alibaba") { service("Alibaba Cloud", "aliyuncs.com", "aliyun.com") }
        org("Cloudflare") {
            service("Cloudflare Workers & Pages", "workers.dev", "pages.dev")
            service("Cloudflare R2", "r2.cloudflarestorage.com")
        }
        org("Oracle") { service("Oracle Cloud", "oraclecloud.com") }
        org("Fly.io") { service("Fly.io", "fly.dev") }
        org("Render") { service("Render", "onrender.com") }
        org("Railway") { service("Railway", "railway.app") }
        org("Supabase") { service("Supabase", "supabase.co") }
        org("Backblaze") { service("Backblaze B2", "backblazeb2.com") }
        org("Wasabi") { service("Wasabi", "wasabisys.com") }
        org("Akamai") { service("Linode Object Storage", "linodeobjects.com") }
        org("GitHub") { service("GitHub Pages", "github.io") }
        org("GitLab") { service("GitLab Pages", "gitlab.io") }
        org("ngrok") { service("ngrok", "ngrok.io", "ngrok.app", "ngrok-free.app") }
    }

    // ── Public DNS resolvers ────────────────────────────────────────────────

    private fun Builder.dnsHosts() = category(DNS) {
        org("Google") { service("Google Public DNS", "dns.google", "dns.google.com") }
        org("Cloudflare") { service("Cloudflare DNS", "cloudflare-dns.com", "one.one.one.one") }
        org("Quad9") { service("Quad9", "quad9.net") }
        org("AdGuard") {
            service(
                "AdGuard DNS",
                "adguard-dns.com", "dns.adguard.com", "dns-unfiltered.adguard.com", "dns-family.adguard.com",
            )
        }
        org("NextDNS") { service("NextDNS", "nextdns.io") }
        org("Cisco") { service("OpenDNS", "opendns.com") }
        org("Mullvad") { service("Mullvad DNS", "dns.mullvad.net") }
        org("Control D") { service("Control D", "controld.com") }
        org("CleanBrowsing") { service("CleanBrowsing", "cleanbrowsing.org") }
        org("Alibaba") { service("AliDNS", "alidns.com") }
        org("Tencent") { service("DNSPod Public DNS", "doh.pub", "dot.pub") }
    }

    private fun Builder.dnsAddresses() = category(DNS) {
        org("Google") {
            service(
                "Google Public DNS",
                "8.8.8.8", "8.8.4.4", "2001:4860:4860::8888", "2001:4860:4860::8844", "2001:4860:4860::6464",
                "2001:4860:4860::64",
            )
        }
        org("Cloudflare") {
            service(
                "Cloudflare DNS",
                "1.1.1.1", "1.0.0.1", "1.1.1.2", "1.0.0.2", "1.1.1.3", "1.0.0.3", "2606:4700:4700::1111",
                "2606:4700:4700::1001", "2606:4700:4700::1112", "2606:4700:4700::1002", "2606:4700:4700::1113",
                "2606:4700:4700::1003", "2606:4700:4700::64", "2606:4700:4700::6400",
            )
        }
        org("Quad9") {
            service(
                "Quad9",
                "9.9.9.9", "149.112.112.112", "9.9.9.10", "149.112.112.10", "9.9.9.11", "149.112.112.11",
                "2620:fe::fe", "2620:fe::9", "2620:fe::10", "2620:fe::fe:10", "2620:fe::11", "2620:fe::fe:11",
            )
        }
        org("AdGuard") {
            service(
                "AdGuard DNS",
                "94.140.14.14", "94.140.15.15", "94.140.14.15", "94.140.15.16", "94.140.14.140", "94.140.14.141",
                "2a10:50c0::ad1:ff", "2a10:50c0::ad2:ff", "2a10:50c0::bad1:ff", "2a10:50c0::bad2:ff",
                "2a10:50c0::1:ff", "2a10:50c0::2:ff",
            )
        }
        org("NextDNS") { service("NextDNS", "45.90.28.0/24", "45.90.30.0/24", "2a07:a8c0::/32", "2a07:a8c1::/32") }
        org("Cisco") {
            service(
                "OpenDNS",
                "208.67.222.222", "208.67.220.220", "208.67.222.123", "208.67.220.123", "2620:119:35::35",
                "2620:119:53::53",
            )
        }
        org("Mullvad") {
            service(
                "Mullvad DNS",
                "194.242.2.2", "194.242.2.3", "194.242.2.4", "194.242.2.5", "194.242.2.6", "194.242.2.9",
                "2a07:e340::2", "2a07:e340::3", "2a07:e340::4", "2a07:e340::5", "2a07:e340::6", "2a07:e340::9",
            )
        }
        org("Control D") {
            service(
                "Control D",
                "76.76.2.0", "76.76.2.1", "76.76.2.2", "76.76.2.3", "76.76.2.4", "76.76.2.5", "76.76.10.0",
                "76.76.10.1", "76.76.10.2", "76.76.10.3", "76.76.10.4", "76.76.10.5", "2606:1a40::",
                "2606:1a40::1", "2606:1a40::2", "2606:1a40::3", "2606:1a40::4", "2606:1a40::5", "2606:1a40:1::",
                "2606:1a40:1::1", "2606:1a40:1::2", "2606:1a40:1::3", "2606:1a40:1::4", "2606:1a40:1::5",
            )
        }
        org("CleanBrowsing") {
            service(
                "CleanBrowsing",
                "185.228.168.9", "185.228.169.9", "185.228.168.10", "185.228.169.11", "185.228.168.168",
                "185.228.169.168",
            )
        }
        org("Alibaba") { service("AliDNS", "223.5.5.5", "223.6.6.6", "2400:3200::1", "2400:3200:baba::1") }
        org("Tencent") { service("DNSPod Public DNS", "119.29.29.29", "1.12.12.12", "120.53.53.53") }
        org("114DNS") { service("114DNS", "114.114.114.114", "114.114.115.115") }
        org("Yandex") {
            service("Yandex DNS", "77.88.8.8", "77.88.8.1", "2a02:6b8::feed:0ff", "2a02:6b8:0:1::feed:0ff")
        }
        org("Lumen") { service("Level 3 resolvers", "4.2.2.1", "4.2.2.2", "4.2.2.3", "4.2.2.4", "4.2.2.5", "4.2.2.6") }
        org("Comodo") { service("Comodo Secure DNS", "8.26.56.26", "8.20.247.20") }
        org("Hurricane Electric") { service("Hurricane Electric DNS", "74.82.42.42") }
    }
}
