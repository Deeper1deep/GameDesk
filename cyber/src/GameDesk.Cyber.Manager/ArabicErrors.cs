using System.Net;
using System.Net.Http;
using GameDesk.Cyber.Manager.Services;

namespace GameDesk.Cyber.Manager.Presentation;

/// <summary>
/// Turns any failure the Manager can hit into one short Arabic sentence for the operator.
/// HTTP status codes, server error codes and English exception text never reach the screen:
/// they are written to ManagerLog and replaced by a message a shop owner can act on.
/// </summary>
public static class ArabicErrors
{
    public const string Unexpected = "حصل خطأ غير متوقع والعملية ما تمتش. جرب تاني، ولو اتكرر ابعت سجل الأعطال.";
    public const string ServerUnreachable = "مش قادر أوصل لخادم الصالة. اتأكد إن الخادم شغال والشبكة متوصلة.";
    public const string ServerSlow = "الخادم اتأخر في الرد. جرب تاني بعد لحظة.";
    public const string ServerBusy = "الخادم مشغول دلوقتي. استنى لحظة وجرب تاني.";
    public const string ServerError = "حصل خطأ في الخادم والعملية ما تمتش. جرب تاني.";
    public const string SignedOut = "انتهت جلسة الدخول. سجّل الدخول من تاني.";
    public const string InvalidCredentials = "اسم المستخدم أو كلمة المرور غلط.";
    public const string Forbidden = "الحساب ده مش مسموح له بالعملية دي.";
    public const string NotFound = "الحاجة المطلوبة مش موجودة. حدّث الشاشة وجرب تاني.";
    public const string Conflict = "العملية مش ممكنة في الحالة الحالية. حدّث الشاشة وجرب تاني.";
    public const string InvalidInput = "البيانات اللي اتدخلت مش صحيحة. راجعها وجرب تاني.";
    public const string InvalidAddress = "عنوان الخادم مش صحيح. اكتبه بالشكل https://اسم-الجهاز:5180";
    public const string AmountOutOfRange = "المبلغ خارج النطاق المسموح. راجع الرقم.";

    // Each of these names the cause, because "can't reach the server" sent the operator looking for a
    // network problem when the address simply used the wrong scheme.
    public const string SchemeMismatch =
        "الاتصال الآمن بالخادم فشل. اتأكد إن العنوان مكتوب بالشكل https://اسم-الجهاز:5180، وإن رقم البورت هو نفسه اللي البرنامج اتثبت بيه.";
    public const string CertificateNotTrusted =
        "شهادة الخادم مش موثوقة على الجهاز ده. شغّل ملف التثبيت تاني على جهاز السيرفر عشان الشهادة تتسجل، وبعدها سجّل الدخول.";
    public const string ConnectionRefused =
        "مفيش حاجة بترد على العنوان ده. اتأكد إن خدمة سيرفر الصالة شغالة على الجهاز، وإن رقم البورت هو نفسه اللي اتثبت بيه.";
    public const string HostUnknown =
        "اسم الخادم اللي في العنوان مش معروف على الشبكة. اكتب اسم الجهاز زي ما هو مكتوب في إعدادات ويندوز، أو 127.0.0.1 لو البرنامج على نفس الجهاز.";
    public const string ServerRejected =
        "فيه حاجة ردت على العنوان ده بس مش خادم صالة. راجع العنوان ورقم البورت.";

    public static bool IsConnectionFailure(Exception exception) => exception switch
    {
        TaskCanceledException => true,
        HttpRequestException { StatusCode: null } => true,
        ServerConnectionException => true,
        _ => false
    };

    public static string Describe(Exception exception)
    {
        switch (exception)
        {
            case ServerConnectionException connection:
                ManagerLog.Error("connect", connection);
                return DescribeConnection(connection);
            case CyberApiException api:
                ManagerLog.Error("api", api);
                return DescribeApi(api);
            case TaskCanceledException:
                ManagerLog.Error("timeout", exception);
                return ServerSlow;
            case HttpRequestException:
                ManagerLog.Error("network", exception);
                return ServerUnreachable;
            case ArgumentOutOfRangeException:
                ManagerLog.Error("input", exception);
                return AmountOutOfRange;
            case ArgumentException argument:
                ManagerLog.Error("input", exception);
                return FromPhrase(argument.Message) ?? InvalidInput;
            case InvalidOperationException operation:
                ManagerLog.Error("operation", exception);
                return FromPhrase(operation.Message) ?? Unexpected;
            default:
                ManagerLog.Error("unexpected", exception);
                return Unexpected;
        }
    }

    private static string DescribeConnection(ServerConnectionException connection) => connection.Failure switch
    {
        ServerConnectionFailure.InvalidAddress => InvalidAddress,
        ServerConnectionFailure.TlsHandshake => SchemeMismatch,
        ServerConnectionFailure.CertificateRejected => CertificateNotTrusted,
        ServerConnectionFailure.ConnectionRefused => ConnectionRefused,
        ServerConnectionFailure.HostNotFound => HostUnknown,
        ServerConnectionFailure.Timeout => ServerSlow,
        ServerConnectionFailure.ServerRejected => ServerRejected,
        _ => ServerUnreachable
    };

    private static string DescribeApi(CyberApiException api)
    {
        if (api.StatusCode == HttpStatusCode.Unauthorized &&
            api.RequestPath?.EndsWith("/api/v1/auth/login", StringComparison.OrdinalIgnoreCase) == true)
        {
            return InvalidCredentials;
        }

        if (!string.IsNullOrWhiteSpace(api.Code) && Codes.TryGetValue(api.Code, out var byCode))
            return byCode;
        if (FromPhrase(api.Detail) is { } byDetail)
            return byDetail;

        return api.StatusCode switch
        {
            HttpStatusCode.BadRequest => InvalidInput,
            HttpStatusCode.Unauthorized => SignedOut,
            HttpStatusCode.Forbidden => Forbidden,
            HttpStatusCode.NotFound => NotFound,
            HttpStatusCode.Conflict => Conflict,
            HttpStatusCode.TooManyRequests => ServerBusy,
            HttpStatusCode.ServiceUnavailable => ServerBusy,
            HttpStatusCode.InternalServerError => ServerError,
            _ when api.StatusCode is not null && (int)api.StatusCode >= 500 => ServerError,
            _ => Unexpected
        };
    }

    private static string? FromPhrase(string? text)
    {
        if (string.IsNullOrWhiteSpace(text))
            return null;

        var value = text.ToLowerInvariant();
        foreach (var (needle, message) in Phrases)
        {
            if (value.Contains(needle, StringComparison.Ordinal))
                return message;
        }

        return null;
    }

    /// <summary>Machine codes the Server returns in its "error" field.</summary>
    private static readonly Dictionary<string, string> Codes = new(StringComparer.OrdinalIgnoreCase)
    {
        ["rate-limit-exceeded"] = ServerBusy,
        ["invalid-setup-input"] = "بيانات الإعداد مش صحيحة. راجعها وجرب تاني.",
        ["already-bootstrapped"] = "حساب المالك متعمل بالفعل. سجّل الدخول بيه.",
        ["device-not-enrolled"] = "الجهاز ده مش مربوط بالخادم. اعمله ربط بكود الربط الأول.",
        ["device-has-active-session"] = "على الجهاز ده جلسة شغالة. اقفلها الأول.",
        ["end-active-session-before-maintenance"] = "فيه جلسة شغالة على الجهاز. اقفلها الأول وبعدين دخّله الصيانة.",
        ["device-not-found"] = "الجهاز مش موجود. حدّث الشاشة وجرب تاني.",
        ["game-package-required"] = "اختار ملف اللعبة الأول.",
        ["invoice-not-found"] = "الفاتورة مش موجودة. حدّث القايمة وجرب تاني.",
        ["session-cleanup-not-stalled"] = "الجهاز مش في حالة تعثر تنظيف.",
        ["session-or-game-not-authorized"] = "الجهاز أو اللعبة مش مسموح بيهم للعميل ده.",
        ["customer-not-found"] = "العميل مش موجود. حدّث الشاشة وجرب تاني.",
        ["deployment-lease-expired"] = "انتهت مهلة تنزيل اللعبة. ابدأ التنزيل تاني.",
        ["manual-profile-deletion-verification-required"] = "لازم تأكيد إن ملف العميل المؤقت اتحذف الأول.",
        ["cleanup-failure-reason-invalid"] = "اكتب سبب واضح من 10 لـ 500 حرف.",
        ["https-required"] = "الخادم بيرفض الاتصال من غير شهادة آمنة. راجع إعداد الشهادة.",
        ["agent-api-version-incompatible"] = "نسخة الوكيل على الجهاز مش متوافقة مع الخادم. حدّث الوكيل.",
        ["multipart-form-required"] = "الملف ما اتبعتش صح. جرب ترفعه تاني."
    };

    /// <summary>Server and client messages that can still reach the Manager as English text.</summary>
    private static readonly (string Needle, string Message)[] Phrases =
    [
        ("http or https server address", InvalidAddress),
        ("sign in is required", "لازم تسجّل الدخول الأول."),
        ("invalid login response", "رد الخادم غير متوقع. جرب تسجّل الدخول تاني."),
        ("empty response", "الخادم رجّع رد فاضي. جرب تاني."),
        ("selected game package was not found", "ملف اللعبة المختار مش موجود."),

        ("a cashier shift is already open", "فيه وردية مفتوحة بالفعل."),
        ("open a cashier shift before starting", "افتح وردية من شاشة الكاشير قبل ما تبدأ جلسة."),
        ("open a cashier shift before recording", "افتح وردية من شاشة الكاشير قبل ما تسجل مصروف."),
        ("open a cashier shift before refunding", "افتح وردية من شاشة الكاشير قبل ما تعمل استرداد."),
        ("complete checkout for every session", "لازم تحصّل كل الجلسات اللي بدأت في الوردية دي قبل ما تقفلها."),
        ("configure an hourly rate", "ظبّط سعر الساعة من شاشة الجلسات والتسعير الأول."),
        ("pricing settings have not been initialized", "ظبّط سعر الساعة من شاشة الجلسات والتسعير الأول."),
        ("pricing values are invalid", "قيم التسعير مش صحيحة. راجعها وجرب تاني."),
        ("counted cash must be zero or greater", "النقدية المعدودة لازم تكون صفر أو أكتر."),
        ("opening cash must be zero or greater", "عهدة البداية لازم تكون صفر أو أكتر."),
        ("payment method must be", "اختار طريقة دفع صحيحة."),
        ("expense description and amount are invalid", "وصف المصروف أو المبلغ مش صحيح."),
        ("a valid invoice number and reason", "اختار فاتورة واكتب سبب من 3 لـ 500 حرف."),
        ("invoice was not found", "الفاتورة مش موجودة. حدّث القايمة وجرب تاني."),
        ("received amount is less than", "المبلغ المستلم أقل من المطلوب."),
        ("payments must match the invoice total", "الدفع بالبطاقة أو المحفظة لازم يساوي إجمالي الفاتورة بالظبط."),
        ("checkout request is invalid", "بيانات التحصيل مش صحيحة."),
        ("the cashier account is unavailable", "حساب الكاشير مش متاح. سجّل الدخول تاني."),

        ("device is not online and available", "الجهاز مش متاح دلوقتي. اتأكد إنه شغال ومتصل."),
        ("device was not found", "الجهاز مش موجود. حدّث الشاشة وجرب تاني."),
        ("a game update is being installed on this pc", "فيه تحديث لعبة بيتثبت على الجهاز ده دلوقتي. استنى لما يخلص."),
        ("only a running session can be paused", "تقدر توقف جلسة شغالة بس."),
        ("only a paused session can be resumed", "تقدر تكمّل جلسة موقوفة بس."),
        ("session is already finished", "الجلسة خلصت بالفعل."),
        ("session was not found", "الجلسة مش موجودة. حدّث الشاشة وجرب تاني."),
        ("end the session before checkout", "اقفل الجلسة الأول وبعدين حصّل."),
        ("additional time must be a whole number", "الوقت الإضافي لازم يكون دقايق كاملة من 1 لـ 1440."),
        ("cannot be extended beyond seven days", "مش ممكن تمدد الجلسة أكتر من سبع أيام."),
        ("additional duration is out of range", "مدة الإضافة أكبر من المسموح."),
        ("session action request is invalid", "طلب العملية على الجلسة مش صحيح."),
        ("session start request is invalid", "بيانات بدء الجلسة مش صحيحة."),

        ("a game with this name already exists", "فيه لعبة بنفس الاسم بالفعل. غيّر الاسم."),
        ("game version already exists", "النسخة دي موجودة بالفعل في القناة دي."),
        ("selected game release was not found", "نسخة اللعبة المختارة مش موجودة."),
        ("no enabled pc has an installation configured", "مفيش جهاز مفعّل عليه اللعبة دي."),
        ("every target pc must have this game installed", "كل الأجهزة المستهدفة لازم تكون اللعبة متثبتة عليها ومفعّلة."),
        ("enter a full local windows path to an exe", "اكتب مسار كامل لملف EXE على نفس الجهاز."),
        ("working directory must be a full local windows path", "مجلد التشغيل لازم يكون مسار كامل على نفس الجهاز."),
        ("launch arguments are too long", "معاملات التشغيل طويلة أو فيها حروف مش مسموحة."),
        ("game details are invalid", "بيانات اللعبة مش صحيحة."),
        ("game depot package path is invalid", "مسار حزمة اللعبة مش صحيح."),
        ("game release metadata or package size is invalid", "بيانات النسخة أو حجم الحزمة مش صحيح."),
        ("uploaded game package exceeds", "حجم حزمة اللعبة أكبر من المسموح."),
        ("game package contains no files", "حزمة اللعبة فاضية."),
        ("game package", "حزمة اللعبة فيها مشكلة. راجع الملف وجرب تاني.")
    ];
}
