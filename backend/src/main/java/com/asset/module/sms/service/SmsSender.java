package com.asset.module.sms.service;

/**
 * 短信发送通道。
 *
 * <p><b>为什么抽一层接口</b>：本期短信没有接入任何服务商，但业务侧（注册、登录、
 * 找回密码、换绑手机）需要预留位置。如果直接把"发短信"写成某个厂商的 SDK 调用，
 * 将来换厂商或补接入就要改业务代码。这里的约定是：
 * <ul>
 *   <li>业务只依赖 {@link #send(String, String, String, int)}；</li>
 *   <li>是否可用由 {@link #configured()} 决定，未配置时前端把入口锁住并展示
 *       {@link #disabledReason()}，而不是让人点了没反应；</li>
 *   <li>接入真实通道 = 提供一个新的实现（或改配置启用内置 HTTP 适配器），
 *       业务代码与前端都不动。</li>
 * </ul>
 */
public interface SmsSender {

    /** 通道名称，仅用于展示与排障，如 generic-http / aliyun / tencent */
    String provider();

    /** 是否已具备发送能力（配置齐全且开关打开） */
    boolean configured();

    /** 不可用的原因：会原样展示给用户，必须是一句人话 */
    String disabledReason();

    /**
     * 下发验证码。
     *
     * <p>失败必须抛异常——调用方据此作废本次验证码，避免"短信没发出去但库里留着可用的码"。
     *
     * @param phone   11 位手机号
     * @param code    6 位数字验证码
     * @param scene   REGISTER / LOGIN / RESET_PASSWORD / BIND_PHONE / CHANGE_PASSWORD
     * @param minutes 有效期（分钟），部分服务商的模板需要这个参数
     */
    void send(String phone, String code, String scene, int minutes);
}
