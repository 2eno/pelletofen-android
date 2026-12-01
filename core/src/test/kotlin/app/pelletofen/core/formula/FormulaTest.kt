package app.pelletofen.core.formula

import java.math.BigDecimal
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.Test

class FormulaTest {
    private fun eval(expr: String, hash: Number? = null): String = Formula.evaluate(expr, hash?.let { BigDecimal(it.toString()) }).toPlainNumber()

    // Required cases from the specification
    @Test fun unaryMinusBindsWeakerThanPower() = assertEquals("-4", eval("-2**2"))

    @Test fun floorDivision() = assertEquals("3", eval("7//2"))

    @Test fun floorDivisionNegative() = assertEquals("-4", eval("-7//2"))

    @Test fun pythonModuloNegative() = assertEquals("2", eval("-7%3"))

    @Test fun ifWithAndOr() = assertEquals("0", eval("IF(5>3 and 2<1,1,0)"))

    @Test fun signedConversion() = assertEquals("-6523.6", eval("(300-65536)/10"))

    @Test fun halfDivision() = assertEquals("20.5", eval("41/2"))

    @Test fun modKeyword() = assertEquals("3", eval("# Mod 16", 19))

    // Further cases
    @Test fun hashSubstitution() = assertEquals("20.5", eval("#/2", 41))

    @Test fun signedFormulaPositive() = assertEquals("21.5", eval("IF(#>32767,(#-65536)/10,#/10)", 215))

    @Test fun signedFormulaNegative() = assertEquals("-0.5", eval("IF(#>32767,(#-65536)/10,#/10)", 65531))

    @Test fun inverseSignedFormula() = assertEquals("65531", eval("IF(#<0,#*10+65536,#*10)", BigDecimal("-0.5")))

    @Test fun precedence() = assertEquals("14", eval("2+3*4"))

    @Test fun parentheses() = assertEquals("20", eval("(2+3)*4"))

    @Test fun powerRightAssociative() = assertEquals("512", eval("2**3**2"))

    @Test fun negativeExponent() = assertEquals("0.5", eval("2**-1"))

    @Test fun moduloPositiveDivisorSign() = assertEquals("-2", eval("7%-3"))

    @Test fun floorDivisionDecimals() = assertEquals("3", eval("7.5//2"))

    @Test fun chainedComparison() = assertEquals("1", eval("1 < 2 < 3"))

    @Test fun chainedComparisonFalse() = assertEquals("0", eval("3 > 2 > 2"))

    @Test fun orReturnsOperand() = assertEquals("5", eval("0 or 5"))

    @Test fun andReturnsOperand() = assertEquals("0", eval("0 and 5"))

    @Test fun notOperator() = assertEquals("1", eval("not 0"))

    @Test fun notBindsWeakerThanComparison() = assertEquals("0", eval("not 1 < 2"))

    @Test fun ternary() = assertEquals("1", eval("1 if # > 10 else 2", 11))

    @Test fun ternaryElse() = assertEquals("2", eval("1 if # > 10 else 2", 3))

    @Test fun intTruncatesTowardsZero() = assertEquals("-3", eval("int(-3.7)"))

    @Test fun floatFunction() = assertEquals("3", eval("float(3)"))

    @Test fun absFunction() = assertEquals("4.5", eval("abs(-4.5)"))

    @Test fun roundHalfEven() = assertEquals("2", eval("round(2.5)"))

    @Test fun roundHalfEvenUp() = assertEquals("4", eval("round(3.5)"))

    @Test fun roundDigits() = assertEquals("2.68", eval("round(2.675, 2)"))

    @Test fun minMax() = assertEquals("7", eval("max(1, min(7, 9), 3)"))

    @Test fun hexLiteral() = assertEquals("255", eval("0xFF"))

    @Test fun bitOperators() = assertEquals("6", eval("(# & 0x0F) | 2", 0x34))

    @Test fun shift() = assertEquals("3", eval("# >> 4", 0x34))

    @Test fun scientific() = assertEquals("1500", eval("1.5e3"))

    @Test fun trueFalse() = assertEquals("1", eval("True and not False"))

    @Test fun ifLowerCase() = assertEquals("7", eval("if(1, 7, 8)"))

    @Test fun modLowerCase() = assertEquals("1", eval("10 mod 3"))

    @Test fun equalsOperators() = assertEquals("1", eval("(1 == 1) and (1 != 2) and (2 <> 3)"))

    @Test fun divisionByZero() {
        assertFailsWith<FormulaException> { eval("1/0") }
        assertFailsWith<FormulaException> { eval("1//0") }
        assertFailsWith<FormulaException> { eval("1%0") }
    }

    @Test fun unknownNamesAreRejected() {
        assertFailsWith<FormulaException> { eval("__import__('os')") }
        assertFailsWith<FormulaException> { eval("os.system(1)") }
        assertFailsWith<FormulaException> { eval("x + 1") }
    }

    @Test fun syntaxErrors() {
        assertFailsWith<FormulaException> { eval("(1+2") }
        assertFailsWith<FormulaException> { eval("1+") }
        assertFailsWith<FormulaException> { eval("1 2") }
        assertFailsWith<FormulaException> { eval("") }
        assertFailsWith<FormulaException> { eval("1 if 2") }
        assertFailsWith<FormulaException> { eval("IF(1,2)") }
        assertFailsWith<FormulaException> { eval("\"a\"") }
    }

    @Test fun missingHash() {
        assertFailsWith<FormulaException> { Formula.evaluate("#+1") }
    }

    @Test fun limitsProtectAgainstAbuse() {
        assertFailsWith<FormulaException> { eval("9**99999") }
        assertFailsWith<FormulaException> { eval("(".repeat(200) + "1" + ")".repeat(200)) }
        assertFailsWith<FormulaException> { eval("1+".repeat(300) + "1") }
        assertFailsWith<FormulaException> { eval("1 << 99") }
    }

    @Test fun truncateLikePythonInt() {
        assertEquals(20L, Formula.evaluateToLong("#*2", BigDecimal("10.4")))
        assertEquals(-20L, Formula.evaluateToLong("#*2", BigDecimal("-10.4")))
        assertEquals(43L, Formula.evaluateToLong("#*2", BigDecimal("21.5")))
    }

    @Test fun plainNumberFormatting() {
        assertEquals("100", BigDecimal("1E+2").toPlainNumber())
        assertEquals("0", BigDecimal("0.000").toPlainNumber())
        assertEquals("20.5", BigDecimal("20.500").toPlainNumber())
    }
}
