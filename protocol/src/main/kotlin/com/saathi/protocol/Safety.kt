package com.saathi.protocol

/**
 * Maya's safety rules. Shared, so the backend (agent, recipes) and the phone (which enforces them
 * locally, whatever the backend asks) apply exactly the same lists.
 *
 * 1. **Never type a password, PIN, OTP or card secret.** [SensitiveFields]
 * 2. **Money apps (banks, UPI, wallets, brokers) are only opened, never operated.** [ProtectedApps]
 * 3. **Send, call, delete, pay and similar need the user's confirmation first.** [RiskyActions]
 * 4. **A Stop button is always on screen while Maya acts.** (enforced by the phone's overlay)
 */
object SafetyRules {
    /** Short forms for prompts and docs. */
    val all: List<String> = listOf(
        "Never type into a password, PIN, OTP, CVV or UPI PIN field. The user types these themselves.",
        "Banking, UPI, wallet and trading apps may only be opened. Never tap, type or scroll inside them.",
        "Before anything that sends, calls, deletes, pays, buys, books, posts or changes an account, ask the user and wait for a yes.",
        "While Maya acts on the screen, a Stop button is always visible, and Stop ends the task at once.",
    )
}

/**
 * Apps that handle money. Maya may open them ("PhonePe kholo") but takes no action inside them.
 * Two layers, because India has hundreds of bank apps: a list of well-known package names, and
 * name/package keywords that catch the rest ("XYZ Bank", "… UPI", "… Wallet").
 */
object ProtectedApps {

    /** Well-known Indian banking, UPI, wallet, card and trading apps. */
    val packages: Map<String, String> = linkedMapOf(
        // UPI and wallets
        "com.phonepe.app" to "PhonePe",
        "com.google.android.apps.nbu.paisa.user" to "Google Pay",
        "net.one97.paytm" to "Paytm",
        "in.org.npci.upiapp" to "BHIM",
        "com.mobikwik_new" to "MobiKwik",
        "com.freecharge.android" to "Freecharge",
        "com.dreamplug.androidapp" to "CRED",
        "com.enstage.wibmo.hdfc" to "PayZapp",
        // Banks
        "com.sbi.lotusintouch" to "YONO SBI",
        "com.sbi.SBIFreedomPlus" to "YONO Lite SBI",
        "com.snapwork.hdfc" to "HDFC Bank",
        "com.csam.icici.bank.imobile" to "ICICI iMobile Pay",
        "com.axis.mobile" to "Axis Mobile",
        "com.msf.kbank.mobile" to "Kotak Bank",
        "com.bankofbaroda.mconnect" to "bob World",
        "com.idfcfirstbank.optimus" to "IDFC FIRST Bank",
        // Trading and investing
        "com.zerodha.kite3" to "Kite by Zerodha",
        "com.nextbillion.groww" to "Groww",
        "in.upstox.pro" to "Upstox",
        "com.msf.angelmobile" to "Angel One",
    )

    private val NAME_WORDS = listOf(
        "bank", "banking", "बैंक", "upi", "wallet", "वॉलेट", "pay", "paisa", "पैसा",
        "demat", "trading", "stocks", "mutual fund", "loan", "credit card", "netbanking", "net banking",
    )
    private val PACKAGE_WORDS = listOf("bank", "upi", "wallet", "paisa", "payment", "netbanking")

    /**
     * True for a money app: listed, or its name or package says bank/UPI/wallet/pay.
     * "pay" must be a word or a name prefix/suffix (GPay, PayZapp, Paytm, Amazon Pay), so "Playstore" or
     * "Display" never match.
     */
    fun isProtected(packageName: String?, appLabel: String? = null): Boolean {
        if (packageName != null && packageName in packages) return true
        val pkg = packageName?.lowercase().orEmpty()
        if (PACKAGE_WORDS.any { word -> pkg.split('.').any { part -> part == word || part.startsWith(word) || part.endsWith(word) } }) return true
        val label = appLabel?.lowercase()?.trim().orEmpty()
        if (label.isEmpty()) return false
        val words = label.split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.isNotEmpty() }
        return NAME_WORDS.any { key ->
            if (' ' in key) key in label
            else words.any { w -> w == key || (key == "pay" && (w.startsWith("pay") || w.endsWith("pay"))) }
        }
    }
}

/**
 * Money websites (net banking, UPI, wallets, brokers, payment pages), the web side of [ProtectedApps]: a bank
 * opened in the browser is protected like the bank's app. Recognised from the browser's address bar.
 */
object ProtectedSites {

    private val DOMAINS = listOf(
        // Banks
        "onlinesbi.sbi", "sbi.co.in", "onlinesbi.com", "hdfcbank.com", "icicibank.com", "axisbank.com", "kotak.com",
        "bankofbaroda.in", "bankofbaroda.com", "pnbindia.in", "netpnb.com", "canarabank.com", "unionbankofindia.co.in",
        "idbibank.in", "indianbank.in", "iob.in", "centralbankofindia.co.in", "yesbank.in", "indusind.com",
        "idfcfirstbank.com", "aubank.in", "federalbank.co.in", "bankofindia.co.in", "ucobank.com",
        // UPI, wallets, payment pages
        "paytm.com", "phonepe.com", "pay.google.com", "paypal.com", "amazonpay.in", "mobikwik.com", "freecharge.in",
        "cred.club", "npci.org.in", "bhimupi.org.in", "billdesk.com", "payu.in", "ccavenue.com", "razorpay.com",
        "cashfree.com", "paysecure.in",
        // Trading
        "zerodha.com", "groww.in", "upstox.com", "angelone.in", "5paisa.com", "dhan.co",
    )
    private val WORDS = listOf("bank", "banking", "netbanking", "upi", "wallet", "paisa", "payment", "pay")

    /** True for a money website: listed, or a part of its name says bank/UPI/wallet/pay ("netbanking.xyz.in"). */
    fun isProtected(host: String?): Boolean {
        val h = host?.lowercase()?.removePrefix("www.")?.takeIf { it.isNotEmpty() } ?: return false
        if (DOMAINS.any { h == it || h.endsWith(".$it") }) return true
        val labels = h.split('.').dropLast(1) // not the top-level domain
        return labels.any { label -> WORDS.any { w -> label == w || label.startsWith(w) || label.endsWith(w) } }
    }

    /** The host shown in a browser's address bar ("onlinesbi.sbi/…", "https://www.hdfcbank.com"), if it is one. */
    fun hostFromAddressBar(text: String?): String? =
        text?.trim()?.takeIf { it.isNotEmpty() && ' ' !in it }?.let(WebLinks::normalize)?.let(UrlPolicy::hostOf)
}

/** Fields Maya must never type into. */
object SensitiveFields {

    private val WORDS = listOf(
        "password", "passcode", "passwd", "pin", "mpin", "m-pin", "upi pin", "otp", "one time password",
        "one-time password", "verification code", "security code", "cvv", "cvc", "card number", "expiry",
        "पासवर्ड", "पिन", "ओटीपी", "सीवीवी", "कोड",
    )

    /** True when the field is a password field, or its hint, label or id names a secret. */
    fun isSensitive(isPassword: Boolean, vararg descriptions: String?): Boolean {
        if (isPassword) return true
        return descriptions.filterNotNull().any { d ->
            val text = d.lowercase().replace('_', ' ').replace('/', ' ')
            val words = text.split(Regex("[^\\p{L}\\p{M}\\p{N}-]+")).filter { it.isNotEmpty() }
            WORDS.any { key -> if (' ' in key || key.length > 4) key in text else key in words }
        }
    }
}

/**
 * One-time codes in text Maya reads (an SMS, a notification, a web page): hidden before the text leaves the
 * phone, so text on screen can never get Maya to pass a code on (the user reads codes themselves).
 */
object SecretCodes {

    private val CONTEXT = listOf(
        "otp", "one time password", "one-time password", "verification", "verify", "code", "passcode", "password",
        "pin", "login", "log in", "sign in", "signin", "authenticat", "2fa", "security",
        "ओटीपी", "कोड", "पिन", "पासवर्ड", "सत्यापन",
    )
    /** 4 to 8 digits standing alone (also "482-913" and "482 913"), not part of a longer number. */
    private val CODE = Regex("""(?<![\p{N}\p{L}])\p{N}{3,4}[ -]?\p{N}{3,4}(?![\p{N}\p{L}])|(?<![\p{N}\p{L}])\p{N}{4,8}(?![\p{N}\p{L}])""")
    const val HIDDEN = "[code hidden]"

    /**
     * [text] with its codes replaced by [HIDDEN] in every line that talks about a code, password or login;
     * other lines unchanged (prices, dates and phone numbers elsewhere stay readable).
     */
    fun mask(text: String): String =
        if ('\n' in text) text.split('\n').joinToString("\n", transform = ::maskLine) else maskLine(text)

    private fun maskLine(line: String): String {
        val lower = line.lowercase()
        if (CONTEXT.none { it in lower }) return line
        return CODE.replace(line, HIDDEN)
    }
}

/** Buttons whose effect leaves the phone or can't be undone: tapping one needs the user's yes first. */
object RiskyActions {

    /** Reaching another person: a spoken "haan" is enough (the user hears whom and what on the card). */
    private val REACH = listOf(
        "send", "भेजें", "भेजो", "भेजिए", "post", "पोस्ट", "share", "शेयर", "reply", "forward", "फ़ॉरवर्ड", "फॉरवर्ड",
        "call", "कॉल", "dial", "voice call", "video call",
    )

    /** Can't be undone, costs money, or changes the phone itself: only the hold button on the phone confirms. */
    private val SERIOUS = listOf(
        // delete / remove
        "delete", "डिलीट", "हटाएं", "हटाएँ", "remove", "clear chat", "clear data", "clear all", "uninstall", "अनइंस्टॉल", "erase", "reset", "block", "report",
        // money / commerce
        "pay", "भुगतान", "पे करें", "buy", "खरीदें", "order", "ऑर्डर", "place order", "checkout", "book", "बुक",
        "subscribe", "purchase", "recharge", "रिचार्ज", "transfer", "add money", "donate",
        // account
        "sign out", "log out", "logout", "लॉग आउट", "submit", "जमा करें", "confirm", "accept", "agree",
        // new apps and what they may do
        "install", "इंस्टॉल", "allow", "अनुमति", "permit", "grant", "enable", "turn on", "चालू करें", "activate", "join", "जुड़ें",
    )

    /** True when [label] (a button's visible text or description) names a risky action. */
    fun needsConfirmation(label: String?): Boolean = matches(label, REACH) || matches(label, SERIOUS)

    /** True when [label] names an action only the hold button may confirm (see [SERIOUS]). */
    fun needsHold(label: String?): Boolean = matches(label, SERIOUS)

    private fun matches(label: String?, keys: List<String>): Boolean {
        val text = label?.lowercase()?.trim().orEmpty()
        if (text.isEmpty()) return false
        val words = text.split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.isNotEmpty() }
        return keys.any { key -> if (' ' in key) key in text else key in words }
    }
}

/**
 * How much a tap must be confirmed, from the button's words and the screen it is on. Some screens decide
 * about the phone itself, whatever a button says: a permission dialog ("Allow"), the app installer, and the
 * switches in Settings (accessibility, unknown apps…).
 */
object TapRisk {
    enum class Level {
        /** Tap at once. */
        NONE,
        /** Ask; a spoken "haan" or the hold button confirms. */
        ASK,
        /** Ask; only the hold button on the phone confirms. */
        HOLD,
    }

    /** Every tap here asks: these screens grant permissions or install apps. */
    private val ALWAYS = setOf(
        "com.google.android.permissioncontroller", "com.android.permissioncontroller",
        "com.google.android.packageinstaller", "com.android.packageinstaller",
    )

    private fun isSettings(packageName: String) =
        packageName == "com.android.settings" || packageName.split('.').any { it.endsWith("settings") }

    /**
     * [label] is everything the button says (its text, description and the text inside it); [toggles] is true
     * for a switch or checkbox.
     */
    fun of(packageName: String?, label: String?, toggles: Boolean = false): Level {
        val pkg = packageName.orEmpty()
        return when {
            pkg in ALWAYS -> Level.HOLD
            toggles && isSettings(pkg) -> Level.HOLD
            RiskyActions.needsHold(label) -> Level.HOLD
            RiskyActions.needsConfirmation(label) -> Level.ASK
            else -> Level.NONE
        }
    }
}
