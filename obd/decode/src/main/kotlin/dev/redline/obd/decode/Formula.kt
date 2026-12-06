package dev.redline.obd.decode

import kotlin.math.abs

/**
 * Formule de conversion compilée à partir d'une chaîne du fichier de config.
 *
 * Grammaire :
 * ```
 * expr    := term (('+' | '-') term)*
 * term    := unary (('*' | '/') unary)*
 * unary   := '-' unary | primary
 * primary := nombre | ident | ident '(' expr (',' expr)* ')' | '(' expr ')'
 * ```
 * Identifiants :
 * - `A`…`Z` (une lettre majuscule) : octets de données non signés de la réponse
 *   (A = premier octet après l'en-tête du service et le PID/DID) ;
 * - tout autre nom (`torque_ref`…) : valeur d'un autre signal, fournie par l'appelant.
 *
 * Fonctions : `s8(x)`, `s16(hi, lo)`, `u16(hi, lo)`, `bit(x, n)`, `min`, `max`, `abs`.
 */
class Formula private constructor(val source: String, private val root: Node) {

    /** Noms de signaux (hors octets A–Z) dont dépend la formule. */
    val dependencies: Set<String> = root.identifiers().filterNot(::isByteVar).toSet()

    /** Plus grand indice d'octet utilisé (A=0) ou -1 si aucun. */
    val maxByteIndex: Int = root.identifiers().filter(::isByteVar).maxOfOrNull { it[0] - 'A' } ?: -1

    fun evaluate(data: ByteArray = ByteArray(0), variables: Map<String, Double> = emptyMap()): Double =
        root.eval(Env(data, variables))

    override fun toString() = source

    private class Env(val data: ByteArray, val vars: Map<String, Double>)

    private sealed interface Node {
        fun eval(env: Env): Double
        fun identifiers(): Sequence<String> = emptySequence()
    }

    private class Num(val v: Double) : Node {
        override fun eval(env: Env) = v
    }

    private class Var(val name: String) : Node {
        override fun eval(env: Env): Double =
            if (isByteVar(name)) {
                val i = name[0] - 'A'
                if (i >= env.data.size) throw FormulaException("Octet $name absent (réponse de ${env.data.size} octet(s))")
                env.data.u(i).toDouble()
            } else {
                env.vars[name] ?: throw FormulaException("Variable inconnue : $name")
            }

        override fun identifiers() = sequenceOf(name)
    }

    private class Unary(val operand: Node) : Node {
        override fun eval(env: Env) = -operand.eval(env)
        override fun identifiers() = operand.identifiers()
    }

    private class Binary(val op: Char, val l: Node, val r: Node) : Node {
        override fun eval(env: Env): Double {
            val a = l.eval(env)
            val b = r.eval(env)
            return when (op) {
                '+' -> a + b
                '-' -> a - b
                '*' -> a * b
                '/' -> if (b == 0.0) throw FormulaException("Division par zéro") else a / b
                else -> error(op)
            }
        }

        override fun identifiers() = l.identifiers() + r.identifiers()
    }

    private class Call(val name: String, val args: List<Node>) : Node {
        init {
            val arity = FUNCTIONS[name] ?: throw FormulaException("Fonction inconnue : $name")
            if (args.size != arity) throw FormulaException("$name attend $arity argument(s), reçu ${args.size}")
        }

        override fun eval(env: Env): Double {
            val v = args.map { it.eval(env) }
            return when (name) {
                "s8" -> v[0].toInt().toByte().toDouble()
                "s16" -> ((v[0].toInt() shl 8) or (v[1].toInt() and 0xFF)).toShort().toDouble()
                "u16" -> (((v[0].toInt() and 0xFF) shl 8) or (v[1].toInt() and 0xFF)).toDouble()
                "bit" -> ((v[0].toInt() shr v[1].toInt()) and 1).toDouble()
                "min" -> minOf(v[0], v[1])
                "max" -> maxOf(v[0], v[1])
                "abs" -> abs(v[0])
                else -> error(name)
            }
        }

        override fun identifiers() = args.asSequence().flatMap { it.identifiers() }
    }

    private class Parser(private val s: String) {
        private var pos = 0

        fun parse(): Node {
            val n = expr()
            skipWs()
            if (pos != s.length) fail("caractère inattendu '${s[pos]}'")
            return n
        }

        private fun expr(): Node {
            var n = term()
            while (true) {
                skipWs()
                val c = peek() ?: return n
                if (c != '+' && c != '-') return n
                pos++
                n = Binary(c, n, term())
            }
        }

        private fun term(): Node {
            var n = unary()
            while (true) {
                skipWs()
                val c = peek() ?: return n
                if (c != '*' && c != '/') return n
                pos++
                n = Binary(c, n, unary())
            }
        }

        private fun unary(): Node {
            skipWs()
            if (peek() == '-') { pos++; return Unary(unary()) }
            if (peek() == '+') { pos++; return unary() }
            return primary()
        }

        private fun primary(): Node {
            skipWs()
            val c = peek() ?: fail("expression incomplète")
            return when {
                c == '(' -> { pos++; val n = expr(); expect(')'); n }
                c.isDigit() || c == '.' -> number()
                c.isLetter() || c == '_' -> {
                    val name = ident()
                    skipWs()
                    if (peek() == '(') {
                        pos++
                        val args = mutableListOf(expr())
                        skipWs()
                        while (peek() == ',') { pos++; args += expr(); skipWs() }
                        expect(')')
                        Call(name, args)
                    } else Var(name)
                }
                else -> fail("caractère inattendu '$c'")
            }
        }

        private fun number(): Node {
            val start = pos
            while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
            val text = s.substring(start, pos)
            return Num(text.toDoubleOrNull() ?: fail("nombre invalide '$text'"))
        }

        private fun ident(): String {
            val start = pos
            while (pos < s.length && (s[pos].isLetterOrDigit() || s[pos] == '_')) pos++
            return s.substring(start, pos)
        }

        private fun expect(c: Char) {
            skipWs()
            if (peek() != c) fail("'$c' attendu")
            pos++
        }

        private fun peek(): Char? = s.getOrNull(pos)
        private fun skipWs() { while (pos < s.length && s[pos].isWhitespace()) pos++ }
        private fun fail(msg: String): Nothing = throw FormulaException("Formule '$s' : $msg (position $pos)")
    }

    companion object {
        private val FUNCTIONS = mapOf("s8" to 1, "s16" to 2, "u16" to 2, "bit" to 2, "min" to 2, "max" to 2, "abs" to 1)

        private fun isByteVar(name: String) = name.length == 1 && name[0] in 'A'..'Z'

        fun parse(source: String): Formula = Formula(source, Parser(source).parse())
    }
}

class FormulaException(message: String) : IllegalArgumentException(message)
