package eu.kanade.tachiyomi.extension.es.catharsisworld

import android.util.Base64
import app.cash.quickjs.QuickJs
import eu.kanade.tachiyomi.multisrc.catharsis.READER_CHANGED
import eu.kanade.tachiyomi.multisrc.catharsis.ReaderSigner
import keiyoushi.utils.aesDecrypt
import keiyoushi.utils.aesGcm
import keiyoushi.utils.sha256
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException

// The chapter loader's field name, cut from the signer's secret
internal val ReaderSigner.loaderField get() = "_" + secret.substring(0, 7)

// base64url of a 12-byte IV and the AES-GCM ciphertext
internal fun ReaderSigner.decryptLoader(blob: String): String {
    val bytes = Base64.decode(blob, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    val key = "$secret:h".sha256()
    return bytes.copyOfRange(IV_SIZE, bytes.size).aesDecrypt(aesGcm(key, bytes.copyOf(IV_SIZE))).decodeToString()
}

private const val IV_SIZE = 12

// The reader build's 64-hex secret
internal object ReaderSecret {
    // [attrs]: the reader vault's `cw-*` data attributes, without the `data-` prefix
    fun extractSecret(bundle: String, attrs: Map<String, String>): String {
        val seed = attrs[SEED_ATTR] ?: throw IOException(READER_CHANGED)
        val module = Module(bundle)

        val candidates = LinkedHashSet<String>()
        for (m in ANCHOR_REGEX.findAll(bundle)) module.functionEnclosing(m.range.first)?.let { candidates.add(it) }
        val hCalled = CALL_H_REGEX.findAll(bundle).map { it.groupValues[1] }.toSet()
        val pCalled = CALL_P_REGEX.findAll(bundle).map { it.groupValues[1] }.toSet()
        for (name in hCalled) if (name in pCalled && module.hasFunction(name)) candidates.add(name)
        if (candidates.isEmpty()) throw IOException(READER_CHANGED)

        val rotationDeps = linkedSetOf<String>()
        module.collect(module.rotationSrc(), rotationDeps)
        val secretDeps = LinkedHashSet(rotationDeps)
        for (name in candidates) module.collect(module.functionSrc(name), secretDeps)
        for (name in candidates) secretDeps.add(name)

        val script = buildString {
            append(STUBS.replace(ATTRS_PLACEHOLDER, attrsLiteral(attrs)).replace(SEED_PLACEHOLDER, jsString(seed)))
            append('\n').append(module.tableSrc).append('\n')
            for (name in rotationDeps) append(module.emit(name)).append('\n')
            append(boundLoops(desugar(module.rotationSrc()))).append(";\n")
            for (name in secretDeps) if (name !in rotationDeps) append(module.emit(name)).append('\n')
            val args = listOf("", jsString(seed), jsString(seed) + "," + jsString(attrs[N_ATTR] ?: ""), "\"h\"", "\"p\"")
            for (name in candidates) for (a in args) append("try{$name($a);}catch(e){}\n")
            val vals = attrs.values.filter { it.isNotEmpty() }.joinToString(",") { jsString(it) }
            append(SELECT.replace(VALS_PLACEHOLDER, "[$vals]"))
        }

        val secret = evaluate(script)
        if (!HEX_64_REGEX.matches(secret)) throw IOException(READER_CHANGED)
        return secret
    }

    private const val SEED_ATTR = "cw-seed"
    private const val N_ATTR = "cw-n"
    private const val SEED_PLACEHOLDER = "__SEED__"
    private const val ATTRS_PLACEHOLDER = "__ATTRS__"
    private const val VALS_PLACEHOLDER = "__VALS__"

    private val ANCHOR_REGEX =
        Regex("""\bsubtle\b|\bcrypto\b|\bdigest\b|\bimportKey\b|\bgetAttribute\b|\bgetElementById\b|\bquerySelector\b|"SHA-256"""")
    private val CALL_H_REGEX = Regex("""([A-Za-z_$][\w$]*)\(\s*"h"\s*\)""")
    private val CALL_P_REGEX = Regex("""([A-Za-z_$][\w$]*)\(\s*"p"\s*\)""")
    private val HEX_64_REGEX = Regex("""[0-9a-f]{64}""")
    private val FOREVER_FOR_REGEX = Regex("""for\s*\(\s*;\s*;\s*\)""")
    private val FOREVER_WHILE_REGEX = Regex("""while\s*\(\s*(?:!!\[\]|!0|true)\s*\)""")
    private val ASYNC_KEYWORD_REGEX = Regex("""\basync\b\s*""")
    private val AWAIT_KEYWORD_REGEX = Regex("""\bawait\b\s*""")

    private fun desugar(src: String): String = src.replace(ASYNC_KEYWORD_REGEX, "").replace(AWAIT_KEYWORD_REGEX, "")

    private fun boundLoops(src: String): String = src
        .replace(FOREVER_FOR_REGEX, "for(var __rc=0;__rc<1000000;__rc++)")
        .replace(FOREVER_WHILE_REGEX, "for(var __rc2=0;__rc2<1000000;__rc2++)")

    private fun attrsLiteral(attrs: Map<String, String>): String = attrs.entries.joinToString(",", "{", "}") { "${jsString("data-" + it.key)}:${jsString(it.value)}" }

    private fun jsString(s: String): String = JsonPrimitive(s).toString()

    private val STUBS = """
        var __ops=[];
        function __utf8(s){var b=[];for(var i=0;i<s.length;i++){var c=s.charCodeAt(i);if(c<128)b.push(c);else if(c<2048){b.push(192|(c>>6));b.push(128|(c&63));}else{b.push(224|(c>>12));b.push(128|((c>>6)&63));b.push(128|(c&63));}}return b;}
        function __str(b){var s='';for(var i=0;i<b.length;){var c=b[i++];if(c<128)s+=String.fromCharCode(c);else if(c<224){s+=String.fromCharCode(((c&31)<<6)|(b[i++]&63));}else{s+=String.fromCharCode(((c&15)<<12)|((b[i++]&63)<<6)|(b[i++]&63));}}return s;}
        function __bytes(d){if(typeof d==='string')return __utf8(d);if(d instanceof Uint8Array)return Array.prototype.slice.call(d);if(d&&d.buffer&&typeof d.byteLength==='number')return Array.prototype.slice.call(new Uint8Array(d.buffer,d.byteOffset||0,d.byteLength));if(d&&typeof d.byteLength==='number')return Array.prototype.slice.call(new Uint8Array(d));if(Array.isArray(d))return d;return __utf8(String(d));}
        function __hex(b){var s='';for(var i=0;i<b.length;i++){s+=(b[i]>>>4).toString(16)+(b[i]&15).toString(16);}return s;}
        var __KK=[0x428a2f98,0x71374491,0xb5c0fbcf,0xe9b5dba5,0x3956c25b,0x59f111f1,0x923f82a4,0xab1c5ed5,0xd807aa98,0x12835b01,0x243185be,0x550c7dc3,0x72be5d74,0x80deb1fe,0x9bdc06a7,0xc19bf174,0xe49b69c1,0xefbe4786,0x0fc19dc6,0x240ca1cc,0x2de92c6f,0x4a7484aa,0x5cb0a9dc,0x76f988da,0x983e5152,0xa831c66d,0xb00327c8,0xbf597fc7,0xc6e00bf3,0xd5a79147,0x06ca6351,0x14292967,0x27b70a85,0x2e1b2138,0x4d2c6dfc,0x53380d13,0x650a7354,0x766a0abb,0x81c2c92e,0x92722c85,0xa2bfe8a1,0xa81a664b,0xc24b8b70,0xc76c51a3,0xd192e819,0xd6990624,0xf40e3585,0x106aa070,0x19a4c116,0x1e376c08,0x2748774c,0x34b0bcb5,0x391c0cb3,0x4ed8aa4a,0x5b9cca4f,0x682e6ff3,0x748f82ee,0x78a5636f,0x84c87814,0x8cc70208,0x90befffa,0xa4506ceb,0xbef9a3f7,0xc67178f2];
        function __sha(msg){var H=[0x6a09e667,0xbb67ae85,0x3c6ef372,0xa54ff53a,0x510e527f,0x9b05688c,0x1f83d9ab,0x5be0cd19];
        var l=msg.length;var w2=msg.concat([0x80]);while(w2.length%64!==56)w2.push(0);var bl=l*8;for(var i=7;i>=0;i--)w2.push((bl/Math.pow(2,i*8))&0xff);
        function rr(x,n){return (x>>>n)|(x<<(32-n));}
        for(var o=0;o<w2.length;o+=64){var w=new Array(64);for(var i=0;i<16;i++)w[i]=((w2[o+i*4]<<24)|(w2[o+i*4+1]<<16)|(w2[o+i*4+2]<<8)|(w2[o+i*4+3]))>>>0;
        for(var i=16;i<64;i++){var s0=rr(w[i-15],7)^rr(w[i-15],18)^(w[i-15]>>>3);var s1=rr(w[i-2],17)^rr(w[i-2],19)^(w[i-2]>>>10);w[i]=(w[i-16]+s0+w[i-7]+s1)>>>0;}
        var a=H[0],b=H[1],c=H[2],d=H[3],e=H[4],f=H[5],g=H[6],h=H[7];
        for(var i=0;i<64;i++){var S1=rr(e,6)^rr(e,11)^rr(e,25);var ch=(e&f)^((~e)&g);var t1=(h+S1+ch+__KK[i]+w[i])>>>0;var S0=rr(a,2)^rr(a,13)^rr(a,22);var mj=(a&b)^(a&c)^(b&c);var t2=(S0+mj)>>>0;h=g;g=f;f=e;e=(d+t1)>>>0;d=c;c=b;b=a;a=(t1+t2)>>>0;}
        H[0]=(H[0]+a)>>>0;H[1]=(H[1]+b)>>>0;H[2]=(H[2]+c)>>>0;H[3]=(H[3]+d)>>>0;H[4]=(H[4]+e)>>>0;H[5]=(H[5]+f)>>>0;H[6]=(H[6]+g)>>>0;H[7]=(H[7]+h)>>>0;}
        var out=[];for(var i=0;i<8;i++)out.push((H[i]>>>24)&0xff,(H[i]>>>16)&0xff,(H[i]>>>8)&0xff,H[i]&0xff);return out;}
        function __hmac(key,msg){if(key.length>64)key=__sha(key);var k=key.slice();while(k.length<64)k.push(0);var ip=[],op=[];for(var i=0;i<64;i++){ip.push(k[i]^0x36);op.push(k[i]^0x5c);}return __sha(op.concat(__sha(ip.concat(msg))));}
        function TextEncoder(){} TextEncoder.prototype.encode=function(s){return new Uint8Array(__utf8(s));};
        var __ATTRS=__ATTRS__;
        function __ga(name){var v=__ATTRS[name];return v===undefined?'':v;}
        var document={createElement:function(){return {};},documentElement:{},getElementById:function(){return {getAttribute:__ga};},querySelector:function(){return {getAttribute:__ga,content:__SEED__};}};
        var window={crypto:{subtle:{
          digest:function(a,d){var mb=__bytes(d);var o=__sha(mb);__ops.push({msg:__str(mb),out:__hex(o)});return new Uint8Array(o).buffer;},
          importKey:function(f,k,a,e,u){return {__k:__bytes(k)};},
          sign:function(a,k,d){var mb=__bytes(d);var o=__hmac(k.__k,mb);__ops.push({msg:__str(mb),out:__hex(o)});return new Uint8Array(o).buffer;},
          decrypt:function(){return new Uint8Array(0).buffer;}}}};
        window.TextEncoder=TextEncoder;
    """.trimIndent()

    private val SELECT = """
        var __vals=__VALS__,__want="";
        for(var __i=0;__i<__ops.length;__i++){var __m=__ops[__i].msg;var __hit=false;for(var __j=0;__j<__vals.length;__j++)if(__m.indexOf(__vals[__j])>=0)__hit=true;if(__hit&&!/[0-9a-f]{64}/.test(__m)){__want=__ops[__i].out;break;}}
        __want;
    """.trimIndent()

    private fun evaluate(script: String): String = try {
        QuickJs.create().use { it.evaluate(script) as String }
    } catch (e: Exception) {
        throw IOException(READER_CHANGED, e)
    }

    private fun isIdent(c: Char) = c.isLetterOrDigit() || c == '_' || c == '$'

    private val ARRAY_DECL_REGEX = Regex("""const\s+[\w$]+\s*=\s*\[""")
    private val DECLARATION_REGEX = Regex("""(?:^|[;{}])\s*(?:const|let|var)\s+""")
    private val NAME_REGEX = Regex("""^\s*([A-Za-z_$][\w$]*)""")
    private val IDENTIFIER_REGEX = Regex("""(?<![\w$])[A-Za-z_$][\w$]*""")
    private val PROVIDED = setOf(
        "window", "document", "TextEncoder", "TextDecoder", "Uint8Array", "Array", "String", "Math",
        "JSON", "atob", "btoa", "process", "globalThis", "crypto", "Promise", "Number", "Object",
        "parseInt", "console", "undefined", "null", "true", "false", "return", "function", "const",
        "let", "var", "if", "else", "for", "while", "new", "await", "async", "typeof", "this", "of",
        "in", "throw", "Error", "try", "catch", "Date",
    )

    private class Module(private val bundle: String) {
        private class Fn(val src: String, val start: Int, val end: Int, val params: Int)

        private val depths = bracketDepths(bundle)

        // Every `function NAME(params){..}`, first definition per name.
        private val functions = buildMap {
            var i = bundle.indexOf("function ")
            while (i >= 0) {
                val before = bundle.getOrNull(i - 1)
                if (before == null || !isIdent(before)) {
                    var p = i + "function ".length
                    while (p < bundle.length && isIdent(bundle[p])) p++
                    val name = bundle.substring(i + "function ".length, p)
                    val paren = skipSpaces(p)
                    if (name.isNotEmpty() && bundle.getOrNull(paren) == '(') {
                        val close = closing(paren)
                        val end = if (close < 0) -1 else functionEnd(close)
                        if (end > 0 && name !in this) {
                            val start = if (ASYNC_BEFORE.containsMatchIn(bundle.substring(maxOf(0, i - 6), i))) i - 6 else i
                            val params = bundle.substring(paren + 1, close).trim()
                            put(name, Fn(bundle.substring(start, end), start, end, if (params.isEmpty()) 0 else params.split(',').size))
                        }
                    }
                }
                i = bundle.indexOf("function ", i + 1)
            }
        }

        // `const|let|var NAME=...` declarator names
        private val varNames = buildSet {
            for (m in DECLARATION_REGEX.findAll(bundle)) {
                val start = m.range.last + 1
                val end = statementEnd(start)
                if (end < 0) continue
                for (part in splitTopLevel(start, end)) {
                    val name = NAME_REGEX.find(part)?.groupValues?.get(1) ?: continue
                    if (name !in functions) add(name)
                }
            }
        }

        // `function NAME(){const X=[..];return NAME=function..}`
        val tableFnName: String = functions.entries.firstOrNull { (name, fn) ->
            fn.params == 0 &&
                ARRAY_DECL_REGEX.containsMatchIn(fn.src) &&
                Regex("""return\s+${Regex.escape(name)}\s*=\s*function""").containsMatchIn(fn.src)
        }?.key ?: throw IOException(READER_CHANGED)

        val tableSrc: String = functions.getValue(tableFnName).src

        fun hasFunction(name: String) = name in functions
        fun functionSrc(name: String) = functions.getValue(name).src

        fun emit(name: String): String {
            val fn = functions[name]
            return if (fn != null) desugar(fn.src) + ";" else "var $name;"
        }

        // `(function(..){..})(TABLE,..)`
        fun rotationSrc(): String {
            val tag = ")($tableFnName,"
            val tagIndex = bundle.indexOf(tag).takeIf { it >= 0 } ?: throw IOException(READER_CHANGED)
            val open = bundle.lastIndexOf("(function(", tagIndex).takeIf { it >= 0 } ?: throw IOException(READER_CHANGED)
            val close = closing(tagIndex + 1).takeIf { it >= 0 } ?: throw IOException(READER_CHANGED)
            return bundle.substring(open, close + 1)
        }

        fun functionEnclosing(offset: Int): String? = functions.entries
            .filter { offset >= it.value.start && offset < it.value.end }
            .maxByOrNull { it.value.end - it.value.start }
            ?.key

        // Transitive module-level dependencies referenced in [src], added to [acc].
        fun collect(src: String, acc: MutableSet<String>) {
            for (id in freeIdentifiers(src)) {
                if (id in PROVIDED || id == tableFnName || id in acc) continue
                val fn = functions[id]
                when {
                    fn != null -> {
                        acc.add(id)
                        collect(fn.src, acc)
                    }
                    id in varNames -> acc.add(id)
                }
            }
        }

        // Index of the bracket closing the one at [open], or -1
        private fun closing(open: Int): Int {
            val depth = depths[open]
            return (open + 1 until bundle.length).firstOrNull { depths[it] == depth } ?: -1
        }

        // End (exclusive) of the function body after the parameters ending at [start], or -1
        private fun functionEnd(start: Int): Int {
            val open = (start until bundle.length).firstOrNull { bundle[it] == '{' && depths[it] >= 0 } ?: return -1
            val close = closing(open)
            return if (close < 0) -1 else close + 1
        }

        // The `;` ending the statement at [start], or -1
        private fun statementEnd(start: Int): Int {
            val depth = depths[start]
            if (depth < 0) return -1
            return (start until bundle.length).firstOrNull { bundle[it] == ';' && depths[it] == depth } ?: -1
        }

        // bundle[start, end) split at the commas on its own depth
        private fun splitTopLevel(start: Int, end: Int): List<String> {
            val depth = depths[start]
            val parts = mutableListOf<String>()
            var from = start
            for (i in start until end) {
                if (bundle[i] == ',' && depths[i] == depth) {
                    parts.add(bundle.substring(from, i))
                    from = i + 1
                }
            }
            parts.add(bundle.substring(from, end))
            return parts
        }

        private fun skipSpaces(from: Int): Int {
            var i = from
            while (i < bundle.length && bundle[i].isWhitespace()) i++
            return i
        }
    }

    // Bracket depth at each index (a closing bracket at its opening's depth), -1 inside string and regex literals
    private fun bracketDepths(code: String): IntArray {
        val depths = IntArray(code.length)
        var depth = 0
        var last = ' '
        var i = 0
        while (i < code.length) {
            val c = code[i]
            when {
                c == '"' || c == '\'' || c == '`' -> i = skipQuoted(code, i, depths)
                c == '/' && (last in REGEX_PRECEDERS || code.startsWith("return", i - 6)) -> i = skipRegex(code, i, depths)
                c == '(' || c == '[' || c == '{' -> depths[i] = depth++
                c == ')' || c == ']' || c == '}' -> depths[i] = --depth
                else -> depths[i] = depth
            }
            if (!c.isWhitespace()) last = c
            i++
        }
        return depths
    }

    private const val REGEX_PRECEDERS = "(,=:[!&|?{};+-*%~^<> "

    // Marks the string at [start] in [depths], returns its closing quote's index
    private fun skipQuoted(code: String, start: Int, depths: IntArray): Int {
        depths[start] = -1
        var i = start + 1
        while (i < code.length && code[i] != code[start]) {
            if (code[i] == '\\') depths[i++] = -1
            if (i < code.length) depths[i] = -1
            i++
        }
        if (i < code.length) depths[i] = -1
        return i
    }

    // Marks the regex literal at [start] in [depths], returns its closing slash's index
    private fun skipRegex(code: String, start: Int, depths: IntArray): Int {
        depths[start] = -1
        var i = start + 1
        var inClass = false
        while (i < code.length) {
            depths[i] = -1
            when (code[i]) {
                '\\' -> if (++i < code.length) depths[i] = -1
                '[' -> inClass = true
                ']' -> inClass = false
                '/' -> if (!inClass) return i
            }
            i++
        }
        return i
    }

    private val ASYNC_BEFORE = Regex("""async\s+$""")

    private fun freeIdentifiers(code: String): Set<String> = IDENTIFIER_REGEX.findAll(stripStrings(code)).map { it.value }.toSet()

    // Replace quoted spans with spaces (manual, to avoid Java regex recursion on long literals).
    private fun stripStrings(code: String): String = buildString(code.length) {
        var i = 0
        while (i < code.length) {
            val c = code[i]
            if (c == '"' || c == '\'' || c == '`') {
                append(' ')
                i++
                while (i < code.length && code[i] != c) {
                    if (code[i] == '\\') {
                        append(' ')
                        i++
                    }
                    if (i < code.length) append(' ')
                    i++
                }
                if (i < code.length) {
                    append(' ')
                    i++
                }
            } else {
                append(c)
                i++
            }
        }
    }
}
