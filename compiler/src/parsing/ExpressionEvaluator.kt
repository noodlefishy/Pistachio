package io.cuttlefish.parsing

import io.cuttlefish.MagicValues

sealed class ExprNode {
	data class Literal(val value: Short) : ExprNode()
	data class ConstRef(val name: String, val line: Int, val col: Int) : ExprNode()
	data class SymbolRef(val name: String, val line: Int, val col: Int) : ExprNode()
	data class UnaryMinus(val inner: ExprNode) : ExprNode()
	data class Binary(val op: Char, val left: ExprNode, val right: ExprNode) : ExprNode()
}

sealed class ExprResult {
	data class Constant(val value: Short) : ExprResult()
	data class Relocatable(val symbolName: String, val addend: Short) : ExprResult()
}

object ExpressionEvaluator {

	private sealed class ExprTok {
		data class Num(val v: Short) : ExprTok()
		data class Const(val name: String) : ExprTok()
		data class Sym(val name: String) : ExprTok()
		data class Op(val c: Char) : ExprTok()
		data class Paren(val open: Boolean) : ExprTok()
	}

	fun parse(raw: String, line: Int, col: Int): ExprNode {
		val tokens = tokeniseExpr(raw, line, col)
		if (tokens.isEmpty()) throw SyntaxException("Empty expression '()'")

		var idx = 0

		fun peek(): ExprTok? = tokens.getOrNull(idx)
		fun consume(): ExprTok = tokens.getOrNull(idx++)
			?: throw SyntaxException("Unexpected end of expression")

		lateinit var parseAddSub: () -> ExprNode

		fun parsePrimary(): ExprNode {
			return when (val t = consume()) {
				is ExprTok.Num -> ExprNode.Literal(t.v)
				is ExprTok.Const -> ExprNode.ConstRef(t.name, line, col)
				is ExprTok.Sym -> ExprNode.SymbolRef(t.name, line, col)
				is ExprTok.Op if t.c == '-' -> ExprNode.UnaryMinus(parsePrimary())
				is ExprTok.Op if t.c == '+' -> parsePrimary()
				is ExprTok.Paren if t.open -> {
					val inner = parseAddSub()
					val close = peek()
					if (close !is ExprTok.Paren || close.open) {
						throw SyntaxException("Expected ')' in expression")
					}
					idx++
					inner
				}
				else -> throw SyntaxException("Unexpected token in expression '$raw'")
			}
		}

		fun parseMulDiv(): ExprNode {
			var left = parsePrimary()
			while (true) {
				val t = peek()
				if (t is ExprTok.Op && (t.c == '*' || t.c == '/')) {
					idx++
					left = ExprNode.Binary(t.c, left, parsePrimary())
				} else break
			}
			return left
		}

		parseAddSub = {
			var left = parseMulDiv()
			while (true) {
				val t = peek()
				if (t is ExprTok.Op && (t.c == '+' || t.c == '-')) {
					idx++
					left = ExprNode.Binary(t.c, left, parseMulDiv())
				} else break
			}
			left
		}

		val root = parseAddSub()
		if (idx < tokens.size) throw SyntaxException("Unexpected trailing tokens in expression '$raw'")
		return root
	}

	fun tryEvalConstant(node: ExprNode, constants: Map<String, Short>): Short? {
		return when (node) {
			is ExprNode.Literal -> node.value
			is ExprNode.ConstRef -> constants[node.name]
				?: MagicValues.entries.find { it.name.equals(node.name, ignoreCase = true) }?.value
			is ExprNode.SymbolRef -> null
			is ExprNode.UnaryMinus -> tryEvalConstant(node.inner, constants)?.let { (-it.toInt()).toShort() }
			is ExprNode.Binary -> {
				val l = tryEvalConstant(node.left, constants)?.toInt() ?: return null
				val r = tryEvalConstant(node.right, constants)?.toInt() ?: return null
				when (node.op) {
					'+' -> (l + r).toShort()
					'-' -> (l - r).toShort()
					'*' -> (l * r).toShort()
					'/' -> {
						if (r == 0) throw SyntaxException("Division by zero in compile-time expression")
						(l / r).toShort()
					}
					else -> null
				}
			}
		}
	}

	fun evaluate(node: ExprNode, constants: Map<String, Short>): ExprResult {
		val pureConst = tryEvalConstant(node, constants)
		if (pureConst != null) return ExprResult.Constant(pureConst)

		return when (node) {
			is ExprNode.ConstRef -> throw SyntaxException("Unknown constant '$${node.name}' in expression")
			is ExprNode.SymbolRef -> ExprResult.Relocatable(node.name, 0)
			is ExprNode.Binary -> {
				val leftConst = tryEvalConstant(node.left, constants)
				val rightConst = tryEvalConstant(node.right, constants)

				when {
					node.op == '+' && rightConst != null -> {
						val leftRes = evaluate(node.left, constants)
						addOffset(leftRes, rightConst.toInt())
					}
					node.op == '+' && leftConst != null -> {
						val rightRes = evaluate(node.right, constants)
						addOffset(rightRes, leftConst.toInt())
					}
					node.op == '-' && rightConst != null -> {
						val leftRes = evaluate(node.left, constants)
						addOffset(leftRes, -rightConst.toInt())
					}
					else -> throw SyntaxException("Unsupported operation '${node.op}' on relocatable symbol (only sym + const or sym - const allowed)")
				}
			}
			is ExprNode.UnaryMinus -> throw SyntaxException("Cannot negate a relocatable symbol address")
			is ExprNode.Literal -> ExprResult.Constant(node.value)
		}
	}

	private fun addOffset(res: ExprResult, offset: Int): ExprResult {
		return when (res) {
			is ExprResult.Constant -> ExprResult.Constant((res.value.toInt() + offset).toShort())
			is ExprResult.Relocatable -> ExprResult.Relocatable(res.symbolName, (res.addend.toInt() + offset).toShort())
		}
	}

	private fun tokeniseExpr(raw: String, line: Int, col: Int): List<ExprTok> {
		val out = mutableListOf<ExprTok>()
		var i = 0
		while (i < raw.length) {
			val ch = raw[i]
			when {
				ch.isWhitespace() -> i++
				ch == '(' -> { out += ExprTok.Paren(true); i++ }
				ch == ')' -> { out += ExprTok.Paren(false); i++ }
				ch == '+' || ch == '*' || ch == '/' -> { out += ExprTok.Op(ch); i++ }
				ch == '-' -> {
					val prev = out.lastOrNull()
					val isUnary = prev == null || prev is ExprTok.Op || (prev is ExprTok.Paren && prev.open)
					if (isUnary && i + 1 < raw.length && raw[i + 1].isDigit()) {
						val numMatch = Regex("""^-0x[0-9a-fA-F]+|^-[0-9]+""").find(raw.substring(i))
						if (numMatch != null) {
							out += ExprTok.Num(parseNumber(numMatch.value))
							i += numMatch.value.length
							continue
						}
					}
					out += ExprTok.Op('-')
					i++
				}
				ch == '\'' -> {
					val charMatch = Regex("""^'([^'\\]|\\[nrt0\\'"])'""").find(raw.substring(i))
						?: throw LexerException(line, col, "Malformed char literal inside expression")
					val inner = charMatch.groupValues[1]
					val c = when (inner) {
						"\\n" -> '\n'; "\\r" -> '\r'; "\\t" -> '\t'; "\\0" -> '\u0000'
						"\\\\" -> '\\'; "\\'" -> '\''; "\\\"" -> '"'
						else -> inner[0]
					}
					out += ExprTok.Num(c.code.toShort())
					i += charMatch.value.length
				}
				ch == '$' -> {
					val m = Regex("""^\$([A-Za-z_][A-Za-z0-9_.]*)""").find(raw.substring(i))
						?: throw LexerException(line, col, "Invalid constant name inside expression")
					out += ExprTok.Const(m.groupValues[1])
					i += m.value.length
				}
				ch.isDigit() -> {
					val m = Regex("""^(0x[0-9a-fA-F]+|[0-9]+)""").find(raw.substring(i))!!
					out += ExprTok.Num(parseNumber(m.value))
					i += m.value.length
				}
				ch.isLetter() || ch == '_' || ch == '.' -> {
					val m = Regex("""^(\.?[a-zA-Z_][a-zA-Z0-9_.]*)""").find(raw.substring(i))!!
					out += ExprTok.Sym(m.value)
					i += m.value.length
				}
				else -> throw LexerException(line, col, "Unexpected character '$ch' in expression '$raw'")
			}
		}
		return out
	}

	private fun parseNumber(str: String): Short {
		return when {
			str.startsWith("0x", ignoreCase = true) -> str.substring(2).toInt(16).toShort()
			str.startsWith("-0x", ignoreCase = true) -> ("-" + str.substring(3)).toInt(16).toShort()
			str.startsWith("0") && str.length > 1 -> str.toInt(8).toShort()
			str.startsWith("-0") && str.length > 2 -> ("-" + str.substring(2)).toInt(8).toShort()
			else -> str.toInt(10).toShort()
		}
	}
}