package co.golink.tester.data.auth

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** As duas formas de "captcha necessário" do servidor (e o que não o é). */
class TurnstileChallengeTest {
    @Test
    fun `codigo captcha_required do login e do user check`() {
        assertTrue(TurnstileChallenge.isRequired(422, """{"code":"captcha_required","message":"Captcha required."}"""))
    }

    @Test
    fun `erro de validacao do Laravel na chave cf_turnstile_token`() {
        val body = """{"message":"The given data was invalid.","errors":{"cf_turnstile_token":["The cf turnstile token field is required."]}}"""
        assertTrue(TurnstileChallenge.isRequired(422, body))
    }

    @Test
    fun `outros 422 e outros codigos nao pedem captcha`() {
        assertFalse(TurnstileChallenge.isRequired(422, """{"message":"x","errors":{"email":["The email field is required."]}}"""))
        assertFalse(TurnstileChallenge.isRequired(422, """{"code":"otp_required"}"""))
        assertFalse(TurnstileChallenge.isRequired(401, """{"code":"captcha_required"}"""))
        assertFalse(TurnstileChallenge.isRequired(422, ""))
        assertFalse(TurnstileChallenge.isRequired(422, "<html>erro</html>"))
        assertFalse(TurnstileChallenge.isRequired(422, """{"code":422,"errors":[]}"""))
    }
}
