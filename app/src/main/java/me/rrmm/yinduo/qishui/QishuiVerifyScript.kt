package me.rrmm.yinduo.qishui

import org.json.JSONObject

/**
 * 汽水安全验证的页面脚本（iOS QishuiVerifyScript）：读官方组件停在哪一步，把原生界面的点击和输入转给它。
 * 只读界面文字和输入框，不碰凭证；发码、提交都由用户点了才执行。
 */
object QishuiVerifyScript {
    enum class Step { LOADING, WEB, SEND, CODE }
    data class Snapshot(val step: Step = Step.LOADING, val length: Int = 6, val hint: String = "", val error: String = "",
                        val resend: String = "", val canResend: Boolean = false)

    fun parse(json: String): Snapshot? = runCatching {
        val o = JSONObject(json)
        Snapshot(Step.valueOf(o.getString("step").uppercase()), o.optInt("length", 6), o.optString("hint"), o.optString("error"),
            o.optString("resend"), o.optBoolean("canResend"))
    }.getOrNull()

    private const val LIBRARY = """
    const shown = el => {
        const r = el.getBoundingClientRect(), s = getComputedStyle(el);
        return r.width > 1 && r.height > 1 && s.visibility !== 'hidden' && s.display !== 'none' && Number(s.opacity) > 0.05;
    };
    const textOf = el => (el.innerText || el.value || '').replace(/\s+/g, ' ').trim();
    const all = [...document.body.querySelectorAll('*')].filter(el => !['SCRIPT', 'STYLE'].includes(el.tagName) && shown(el));
    // 同一段文字层层嵌套时取最里面那个，点击会冒泡到外层。
    const find = re => all.filter(el => { const t = textOf(el); return t.length <= 16 && re.test(t); })
        .filter((el, _, list) => !list.some(o => o !== el && el.contains(o)))[0];
    const body = textOf(document.body);
    const inputs = all.filter(el => el.tagName === 'INPUT' && !['hidden', 'password', 'checkbox', 'radio', 'submit', 'button'].includes(el.type));
    const boxes = inputs.filter(el => el.maxLength === 1);
    const single = inputs.find(el => /验证码|code/i.test([el.placeholder, el.name, el.id, el.className, el.autocomplete].join(' ')))
        || (inputs.length === 1 && /验证码/.test(body) && !/手机号|密码/.test(inputs[0].placeholder || '') ? inputs[0] : null);
    const fields = boxes.length >= 4 ? boxes : single ? [single] : [];
    const captcha = all.some(el => { const r = el.getBoundingClientRect();
        return r.width > 120 && r.height > 80 && (el.tagName === 'IFRAME' || /captcha/i.test(el.id + ' ' + (el.getAttribute('class') || ''))); })
        || /拖动滑块|按住滑块|拼图|依次点击/.test(body);
    const uplink = /编辑短信|(^|[^已])发送[^，。]{0,12}[至到]\s*\d{4,}/.test(body);
    const sendButton = find(/^(获取|发送|重新获取|重新发送|重发)(短信)?(验证码|短信验证码?|验证)?([（(]?\s*\d+\s*[sS秒]?\s*[)）]?)?$|短信验证码?(验证)?$|^\d+\s*[sS秒]\s*后?(重新|重发|可重)/);
    const submitButton = find(/^(验证|确定|确认|提交|下一步|完成|登录|立即验证)$/);
    const off = el => !el || Boolean(el.closest('[disabled],[aria-disabled="true"]')) || /disabled/i.test(el.getAttribute('class') || '');
    """

    const val SNAPSHOT = "(() => { if (!document.body) return '{\"step\":\"loading\"}';" + LIBRARY + """
    const step = !body && !inputs.length && !captcha ? 'loading' : captcha || uplink ? 'web' : fields.length ? 'code' : sendButton ? 'send' : 'web';
    const leaf = re => all.filter(el => !el.children.length).map(textOf).find(t => t.length > 3 && t.length <= 60 && re.test(t)) || '';
    const limit = fields.length > 1 ? fields.length : fields[0] && fields[0].maxLength > 1 ? fields[0].maxLength : 6;
    const resend = sendButton ? textOf(sendButton) : '';
    return JSON.stringify({step, length: Math.min(Math.max(limit, 4), 8), hint: leaf(/\d{2,3}\s*\*{2,}|已发送|为了保护/),
        error: leaf(/错误|有误|失效|过期|频繁|失败|不正确|上限/), resend,
        canResend: Boolean(sendButton) && !off(sendButton) && !/\d/.test(resend), canSubmit: Boolean(submitButton)});
    })()
    """

    /** 点官方组件的「获取验证码 / 短信验证」；找不到返回 false。 */
    const val SEND = "(() => {" + LIBRARY + "if (!sendButton) return false; sendButton.click(); return true; })()"

    /** 填码；组件不会满位自动提交时再点它的确认键。 */
    fun submit(code: String) = "(async () => { const code = ${JSONObject.quote(code)};" + LIBRARY + SUBMIT + "})()"
    private const val SUBMIT = """
    if (!fields.length) return false;
    const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
    const put = (el, value) => {
        el.focus();
        setter.call(el, value);
        el.dispatchEvent(new Event('input', {bubbles: true}));
        el.dispatchEvent(new Event('change', {bubbles: true}));
    };
    if (fields.length > 1) fields.forEach((el, i) => put(el, code[i] || ''));
    else put(fields[0], code);
    await new Promise(r => setTimeout(r, 350));
    if (submitButton && submitButton.isConnected && shown(submitButton) && !off(submitButton)) submitButton.click();
    return true;
    """
}
