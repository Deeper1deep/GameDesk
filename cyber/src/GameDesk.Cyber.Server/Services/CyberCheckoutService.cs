using System.Text.Json;
using System.Data;
using GameDesk.Cyber.Server.Domain;
using GameDesk.Cyber.Server.Persistence;
using Microsoft.EntityFrameworkCore;

namespace GameDesk.Cyber.Server.Services;

public enum CheckoutServiceError
{
    SessionNotFound,
    InvoiceNotFound,
    InvalidRequest,
    SessionNotCompleted,
    AlreadyPaid,
    ShiftNotOpen,
    ShiftAlreadyOpen,
    ShiftHasUnpaidSessions
}

public sealed class CheckoutServiceException(
    CheckoutServiceError error, string message) : Exception(message)
{
    public CheckoutServiceError Error { get; } = error;
}

public sealed record CyberInvoiceView(
    Guid PaymentId,
    string InvoiceNumber,
    Guid SessionId,
    string DeviceName,
    DateTimeOffset SessionStartedAtUtc,
    DateTimeOffset SessionEndedAtUtc,
    long ActiveMilliseconds,
    long AmountMinor,
    string PaymentMethod,
    long ReceivedMinor,
    long ChangeMinor,
    string CashierDisplayName,
    DateTimeOffset PaidAtUtc,
    string Status,
    DateTimeOffset? RefundedAtUtc,
    string? RefundReason,
    DateTimeOffset? CancelledAtUtc,
    string? CancellationReason);

public sealed record CyberShiftView(
    Guid? ShiftId,
    bool IsOpen,
    string? OpenedBy,
    DateTimeOffset? OpenedAtUtc,
    long OpeningFloatMinor,
    long CashPaymentsMinor,
    long CashRefundsMinor,
    long CashExpensesMinor,
    long ExpectedCashMinor,
    DateTimeOffset? ClosedAtUtc,
    long? CountedCashMinor,
    long? CashDifferenceMinor);

public sealed record CyberExpenseView(
    Guid ExpenseId, string Description, string PaymentMethod,
    long AmountMinor, DateTimeOffset CreatedAtUtc);

public sealed record CyberCompletedSessionView(
    Guid SessionId,
    Guid DeviceId,
    string DeviceName,
    DateTimeOffset StartedAtUtc,
    DateTimeOffset? EndedAtUtc,
    long ActiveMilliseconds,
    long AmountDueMinor,
    bool IsPaid,
    string? InvoiceNumber);

public sealed record CyberDailyReportView(
    DateOnly Date,
    long TotalSalesMinor,
    long CashSalesMinor,
    long CardSalesMinor,
    long WalletSalesMinor,
    long TransferSalesMinor,
    long TotalExpensesMinor,
    long CashExpensesMinor,
    long TotalRefundsMinor,
    long TotalCancelledMinor,
    long NetRevenueMinor,
    int PaidSessionsCount);

public sealed class CyberCheckoutService(
    CyberDbContext database,
    TimeProvider timeProvider)
{
    public async Task<CyberInvoiceView> CheckoutAsync(
        Guid sessionId,
        string paymentMethod,
        long receivedMinor,
        Guid idempotencyKey,
        Guid actorUserId,
        CancellationToken cancellationToken)
    {
        if (sessionId == Guid.Empty || idempotencyKey == Guid.Empty ||
            receivedMinor < 0 || actorUserId == Guid.Empty)
            throw Invalid("Checkout request is invalid.");

        var method = NormalizeMethod(paymentMethod);
        await using var transaction = await database.Database.BeginTransactionAsync(
            IsolationLevel.Serializable, cancellationToken);

        var existing = await database.Payments.AsNoTracking()
            .SingleOrDefaultAsync(x => x.SessionId == sessionId, cancellationToken);
        if (existing is not null)
        {
            if (existing.IdempotencyKey == idempotencyKey)
            {
                var replayInvoice = await GetInvoiceAsync(existing.InvoiceNumber, cancellationToken);
                return replayInvoice ?? throw new InvalidOperationException(
                    "A recorded payment has no readable invoice.");
            }

            throw new CheckoutServiceException(
                CheckoutServiceError.AlreadyPaid,
                "This session has already been paid. Use its existing invoice.");
        }

        var session = await database.Sessions.Include(x => x.Device)
            .SingleOrDefaultAsync(x => x.Id == sessionId, cancellationToken);
        if (session is null)
            throw new CheckoutServiceException(CheckoutServiceError.SessionNotFound, "Session was not found.");

        if (session.Status != CyberSessionStatus.Completed ||
            session.EndedAtUtc is null ||
            session.FinalPlayChargeMinor is null)
            throw new CheckoutServiceException(
                CheckoutServiceError.SessionNotCompleted,
                "End the session before checkout.");

        var cashier = await database.Users.AsNoTracking()
            .SingleOrDefaultAsync(x => x.Id == actorUserId && x.IsEnabled, cancellationToken);
        if (cashier is null)
            throw Invalid("The cashier account is unavailable.");

        if (session.ShiftId is null)
            throw new CheckoutServiceException(
                CheckoutServiceError.ShiftNotOpen,
                "This session has no recorded cashier shift and cannot be checked out safely.");

        var shift = await database.Shifts
            .SingleOrDefaultAsync(x => x.Id == session.ShiftId.Value && x.OpenShiftKey == 1, cancellationToken);
        if (shift is null)
            throw new CheckoutServiceException(
                CheckoutServiceError.ShiftNotOpen,
                "The cashier shift assigned to this session is no longer open.");

        var amount = session.FinalPlayChargeMinor.Value;
        if (receivedMinor < amount)
            throw Invalid("The received amount is less than the amount due.");
        if (!string.Equals(method, "Cash", StringComparison.Ordinal) && receivedMinor != amount)
            throw Invalid("Card, wallet, and transfer payments must match the invoice total.");

        var now = timeProvider.GetUtcNow();
        var payment = new CyberPayment
        {
            SessionId = session.Id,
            ShiftId = shift.Id,
            CashierUserId = cashier.Id,
            IdempotencyKey = idempotencyKey,
            InvoiceNumber = $"GDC-{now:yyyyMMdd}-{Guid.NewGuid():N}".Substring(0, 22).ToUpperInvariant(),
            PaymentMethod = method,
            AmountMinor = amount,
            ReceivedMinor = receivedMinor,
            ChangeMinor = method == "Cash" ? receivedMinor - amount : 0,
            DeviceNameSnapshot = session.Device.DisplayName,
            SessionStartedAtUtc = session.StartedAtUtc,
            SessionEndedAtUtc = session.EndedAtUtc.Value,
            ActiveMilliseconds = session.AccumulatedActiveMilliseconds,
            CashierDisplayNameSnapshot = cashier.DisplayName,
            PaidAtUtc = now,
            PaidAtUtcUnixMilliseconds = now.ToUnixTimeMilliseconds()
        };

        database.Payments.Add(payment);
        WriteAudit(cashier, "checkout.paid", "session", session.Id.ToString("D"), new
        {
            paymentId = payment.Id,
            payment.InvoiceNumber,
            payment.AmountMinor,
            payment.PaymentMethod,
            payment.ReceivedMinor,
            payment.ChangeMinor
        }, now);
        await database.SaveChangesAsync(cancellationToken);
        await transaction.CommitAsync(cancellationToken);
        return ToInvoice(payment);
    }

    public async Task<CyberInvoiceView?> GetInvoiceAsync(
        string invoiceNumber,
        CancellationToken cancellationToken)
    {
        if (string.IsNullOrWhiteSpace(invoiceNumber))
            return null;

        var payment = await database.Payments.AsNoTracking()
            .SingleOrDefaultAsync(x => x.InvoiceNumber == invoiceNumber.Trim(), cancellationToken);
        return payment is null ? null : ToInvoice(payment);
    }

    public async Task<IReadOnlyList<CyberInvoiceView>> GetInvoicesAsync(CancellationToken cancellationToken)
    {
        var payments = await database.Payments.AsNoTracking()
            .OrderByDescending(x => x.PaidAtUtcUnixMilliseconds)
            .Take(500)
            .ToListAsync(cancellationToken);
        return payments.Select(ToInvoice).ToArray();
    }

    public Task<CyberInvoiceView> RefundInvoiceAsync(
        string invoiceNumber, string reason, Guid actorUserId, CancellationToken cancellationToken) =>
        AdjustInvoiceAsync(invoiceNumber, reason, actorUserId, refund: true, cancellationToken);

    public Task<CyberInvoiceView> CancelInvoiceAsync(
        string invoiceNumber, string reason, Guid actorUserId, CancellationToken cancellationToken) =>
        AdjustInvoiceAsync(invoiceNumber, reason, actorUserId, refund: false, cancellationToken);

    private async Task<CyberInvoiceView> AdjustInvoiceAsync(
        string invoiceNumber, string reason, Guid actorUserId, bool refund, CancellationToken cancellationToken)
    {
        var cleanReason = reason?.Trim() ?? string.Empty;
        if (string.IsNullOrWhiteSpace(invoiceNumber) || cleanReason.Length is < 3 or > 500 ||
            actorUserId == Guid.Empty)
            throw Invalid("A valid invoice number and reason (3–500 characters) are required.");

        await using var transaction = await database.Database.BeginTransactionAsync(
            IsolationLevel.Serializable, cancellationToken);
        var payment = await database.Payments.SingleOrDefaultAsync(
            x => x.InvoiceNumber == invoiceNumber.Trim(), cancellationToken);
        if (payment is null)
            throw new CheckoutServiceException(CheckoutServiceError.InvoiceNotFound, "Invoice was not found.");
        if (payment.RefundedAtUtc is not null || payment.CancelledAtUtc is not null)
            throw Invalid("This invoice has already been refunded or cancelled.");

        var actor = await database.Users.SingleOrDefaultAsync(
            x => x.Id == actorUserId && x.IsEnabled, cancellationToken);
        if (actor is null)
            throw Invalid("The manager account is unavailable.");

        var now = timeProvider.GetUtcNow();
        if (refund)
        {
            if (payment.PaymentMethod == "Cash")
            {
                var refundShift = await database.Shifts.SingleOrDefaultAsync(
                    x => x.OpenShiftKey == 1, cancellationToken);
                if (refundShift is null)
                    throw new CheckoutServiceException(
                        CheckoutServiceError.ShiftNotOpen,
                        "Open a cashier shift before refunding a cash invoice.");
                payment.RefundShiftId = refundShift.Id;
            }
            payment.RefundedAtUtc = now;
            payment.RefundedAtUtcUnixMilliseconds = now.ToUnixTimeMilliseconds();
            payment.RefundReason = cleanReason;
            payment.RefundedByUserId = actor.Id;
        }
        else
        {
            payment.CancelledAtUtc = now;
            payment.CancelledAtUtcUnixMilliseconds = now.ToUnixTimeMilliseconds();
            payment.CancellationReason = cleanReason;
            payment.CancelledByUserId = actor.Id;
        }

        WriteAudit(actor, refund ? "invoice.refunded" : "invoice.cancelled",
            "invoice", payment.InvoiceNumber, new
            {
                payment.Id,
                payment.InvoiceNumber,
                payment.AmountMinor,
                reason = cleanReason
            }, now);
        await database.SaveChangesAsync(cancellationToken);
        await transaction.CommitAsync(cancellationToken);
        return ToInvoice(payment);
    }

    public async Task<CyberShiftView> GetCurrentShiftAsync(CancellationToken cancellationToken)
    {
        // OpenShiftKey is protected by a unique index, so there can be at most one
        // open shift. Avoid ordering by DateTimeOffset: SQLite cannot translate that
        // ordering consistently, which made this endpoint fail at query translation.
        var shift = await database.Shifts.AsNoTracking()
            .SingleOrDefaultAsync(x => x.OpenShiftKey == 1, cancellationToken);
        return shift is null
            ? new CyberShiftView(null, false, null, null, 0, 0, 0, 0, 0, null, null, null)
            : await BuildShiftViewAsync(shift, cancellationToken);
    }

    public async Task<CyberShiftView> OpenShiftAsync(
        long openingFloatMinor,
        Guid actorUserId,
        CancellationToken cancellationToken)
    {
        if (openingFloatMinor < 0 || actorUserId == Guid.Empty)
            throw Invalid("Opening cash must be zero or greater.");

        await using var transaction = await database.Database.BeginTransactionAsync(
            IsolationLevel.Serializable, cancellationToken);
        var alreadyOpen = await database.Shifts.AnyAsync(
            x => x.OpenShiftKey == 1, cancellationToken);
        if (alreadyOpen)
            throw new CheckoutServiceException(
                CheckoutServiceError.ShiftAlreadyOpen,
                "A cashier shift is already open.");

        var actor = await database.Users.SingleOrDefaultAsync(
            x => x.Id == actorUserId && x.IsEnabled, cancellationToken);
        if (actor is null)
            throw Invalid("The cashier account is unavailable.");

        var now = timeProvider.GetUtcNow();
        var shift = new CyberShift
        {
            OpenedByUserId = actorUserId,
            OpenedAtUtc = now,
            OpeningFloatMinor = openingFloatMinor,
            OpenShiftKey = 1
        };
        database.Shifts.Add(shift);
        WriteAudit(actor, "shift.opened", "shift", shift.Id.ToString("D"), new
        {
            shift.OpeningFloatMinor,
            shift.OpenedAtUtc
        }, now);
        await database.SaveChangesAsync(cancellationToken);
        await transaction.CommitAsync(cancellationToken);
        return await BuildShiftViewAsync(shift, cancellationToken);
    }

    public async Task<CyberShiftView> CloseShiftAsync(
        long countedCashMinor,
        Guid actorUserId,
        CancellationToken cancellationToken)
    {
        if (countedCashMinor < 0 || actorUserId == Guid.Empty)
            throw Invalid("Counted cash must be zero or greater.");

        await using var transaction = await database.Database.BeginTransactionAsync(
            IsolationLevel.Serializable, cancellationToken);
        var shift = await database.Shifts.SingleOrDefaultAsync(
            x => x.OpenShiftKey == 1, cancellationToken);
        if (shift is null)
            throw new CheckoutServiceException(
                CheckoutServiceError.ShiftNotOpen,
                "There is no open cashier shift to close.");

        var actor = await database.Users.SingleOrDefaultAsync(
            x => x.Id == actorUserId && x.IsEnabled, cancellationToken);
        if (actor is null)
            throw Invalid("The cashier account is unavailable.");

        var hasUnpaidSessions = await database.Sessions.AnyAsync(
            session => session.ShiftId == shift.Id &&
                       session.Status != CyberSessionStatus.Cancelled &&
                       !database.Payments.Any(payment => payment.SessionId == session.Id),
            cancellationToken);
        if (hasUnpaidSessions)
            throw new CheckoutServiceException(
                CheckoutServiceError.ShiftHasUnpaidSessions,
                "Complete checkout for every session started during this shift before closing it.");

        var cashPayments = await database.Payments
            .Where(x => x.ShiftId == shift.Id && x.PaymentMethod == "Cash")
            .SumAsync(x => (long?)x.AmountMinor, cancellationToken) ?? 0;
        var cashRefunds = await database.Payments
            .Where(x => x.RefundShiftId == shift.Id && x.PaymentMethod == "Cash" && x.RefundedAtUtc != null)
            .SumAsync(x => (long?)x.AmountMinor, cancellationToken) ?? 0;
        var cashExpenses = await database.Expenses
            .Where(x => x.ShiftId == shift.Id && x.PaymentMethod == "Cash")
            .SumAsync(x => (long?)x.AmountMinor, cancellationToken) ?? 0;
        var expectedCash = checked(shift.OpeningFloatMinor + cashPayments - cashRefunds - cashExpenses);

        shift.ClosedByUserId = actorUserId;
        shift.ClosedAtUtc = timeProvider.GetUtcNow();
        shift.OpenShiftKey = null;
        shift.CountedCashMinor = countedCashMinor;
        shift.ExpectedCashMinor = expectedCash;
        shift.CashDifferenceMinor = countedCashMinor - expectedCash;
        WriteAudit(actor, "shift.closed", "shift", shift.Id.ToString("D"), new
        {
            countedCashMinor,
            expectedCashMinor = expectedCash,
            cashDifferenceMinor = shift.CashDifferenceMinor
        }, shift.ClosedAtUtc.Value);

        await database.SaveChangesAsync(cancellationToken);
        await transaction.CommitAsync(cancellationToken);
        return await BuildShiftViewAsync(shift, cancellationToken);
    }

    public async Task<CyberExpenseView> AddExpenseAsync(
        string description,
        string paymentMethod,
        long amountMinor,
        Guid actorUserId,
        CancellationToken cancellationToken)
    {
        var cleanDescription = description?.Trim() ?? string.Empty;
        if (cleanDescription.Length is < 2 or > 240 || amountMinor <= 0 || actorUserId == Guid.Empty)
            throw Invalid("Expense description and amount are invalid.");

        var method = NormalizeMethod(paymentMethod);
        await using var transaction = await database.Database.BeginTransactionAsync(
            IsolationLevel.Serializable, cancellationToken);
        var shift = await database.Shifts.SingleOrDefaultAsync(
            x => x.OpenShiftKey == 1, cancellationToken);
        if (shift is null)
            throw new CheckoutServiceException(
                CheckoutServiceError.ShiftNotOpen,
                "Open a cashier shift before recording expenses.");

        var actor = await database.Users.SingleOrDefaultAsync(
            x => x.Id == actorUserId && x.IsEnabled, cancellationToken);
        if (actor is null)
            throw Invalid("The cashier account is unavailable.");

        var now = timeProvider.GetUtcNow();
        var expense = new CyberExpense
        {
            ShiftId = shift.Id,
            RecordedByUserId = actorUserId,
            Description = cleanDescription,
            PaymentMethod = method,
            AmountMinor = amountMinor,
            CreatedAtUtc = now,
            CreatedAtUtcUnixMilliseconds = now.ToUnixTimeMilliseconds()
        };
        database.Expenses.Add(expense);
        WriteAudit(actor, "expense.recorded", "shift", shift.Id.ToString("D"), new
        {
            expense.Id,
            expense.PaymentMethod,
            expense.AmountMinor
        }, now);
        await database.SaveChangesAsync(cancellationToken);
        await transaction.CommitAsync(cancellationToken);
        return new CyberExpenseView(
            expense.Id, expense.Description, expense.PaymentMethod,
            expense.AmountMinor, expense.CreatedAtUtc);
    }

    public async Task<IReadOnlyList<CyberCompletedSessionView>> GetCompletedSessionsAsync(
        CancellationToken cancellationToken)
    {
        var sessions = await database.Sessions.AsNoTracking()
            .Include(x => x.Device)
            .Where(x => x.Status == CyberSessionStatus.Completed && x.EndedAtUtc != null)
            .OrderByDescending(x => x.EndedAtUtc)
            .Take(250)
            .ToListAsync(cancellationToken);
        var sessionIds = sessions.Select(x => x.Id).ToArray();
        var payments = await database.Payments.AsNoTracking()
            .Where(x => sessionIds.Contains(x.SessionId))
            .ToDictionaryAsync(x => x.SessionId, cancellationToken);

        return sessions.Select(session =>
        {
            payments.TryGetValue(session.Id, out var payment);
            return new CyberCompletedSessionView(
                session.Id, session.DeviceId, session.Device.DisplayName,
                session.StartedAtUtc, session.EndedAtUtc,
                session.AccumulatedActiveMilliseconds,
                session.FinalPlayChargeMinor ?? 0,
                payment is not null,
                payment?.InvoiceNumber);
        }).ToArray();
    }

    public async Task<CyberDailyReportView> GetDailyReportAsync(
        DateOnly date,
        CancellationToken cancellationToken)
    {
        var localStart = DateTime.SpecifyKind(date.ToDateTime(TimeOnly.MinValue), DateTimeKind.Unspecified);
        var localEnd = DateTime.SpecifyKind(date.AddDays(1).ToDateTime(TimeOnly.MinValue), DateTimeKind.Unspecified);
        var fromUtc = new DateTimeOffset(TimeZoneInfo.ConvertTimeToUtc(localStart, TimeZoneInfo.Local));
        var toUtc = new DateTimeOffset(TimeZoneInfo.ConvertTimeToUtc(localEnd, TimeZoneInfo.Local));
        var fromUnixMilliseconds = fromUtc.ToUnixTimeMilliseconds();
        var toUnixMilliseconds = toUtc.ToUnixTimeMilliseconds();
        var payments = database.Payments.AsNoTracking()
            .Where(x => x.PaidAtUtcUnixMilliseconds >= fromUnixMilliseconds &&
                        x.PaidAtUtcUnixMilliseconds < toUnixMilliseconds &&
                        (x.CancelledAtUtcUnixMilliseconds == 0 ||
                         x.CancelledAtUtcUnixMilliseconds >= toUtc.ToUnixTimeMilliseconds()));
        var expenses = database.Expenses.AsNoTracking()
            .Where(x => x.CreatedAtUtcUnixMilliseconds >= fromUnixMilliseconds &&
                        x.CreatedAtUtcUnixMilliseconds < toUnixMilliseconds);

        var total = await payments.SumAsync(x => (long?)x.AmountMinor, cancellationToken) ?? 0;
        var cash = await payments.Where(x => x.PaymentMethod == "Cash")
            .SumAsync(x => (long?)x.AmountMinor, cancellationToken) ?? 0;
        var card = await payments.Where(x => x.PaymentMethod == "Card")
            .SumAsync(x => (long?)x.AmountMinor, cancellationToken) ?? 0;
        var wallet = await payments.Where(x => x.PaymentMethod == "Wallet")
            .SumAsync(x => (long?)x.AmountMinor, cancellationToken) ?? 0;
        var transfer = await payments.Where(x => x.PaymentMethod == "Transfer")
            .SumAsync(x => (long?)x.AmountMinor, cancellationToken) ?? 0;
        var totalExpenses = await expenses.SumAsync(x => (long?)x.AmountMinor, cancellationToken) ?? 0;
        var cashExpenses = await expenses.Where(x => x.PaymentMethod == "Cash")
            .SumAsync(x => (long?)x.AmountMinor, cancellationToken) ?? 0;
        var totalRefunds = await database.Payments.AsNoTracking()
            .Where(x => x.RefundedAtUtcUnixMilliseconds >= fromUnixMilliseconds &&
                        x.RefundedAtUtcUnixMilliseconds < toUnixMilliseconds)
            .SumAsync(x => (long?)x.AmountMinor, cancellationToken) ?? 0;
        var totalCancelled = await database.Payments.AsNoTracking()
            .Where(x => x.CancelledAtUtcUnixMilliseconds >= fromUnixMilliseconds &&
                        x.CancelledAtUtcUnixMilliseconds < toUnixMilliseconds)
            .SumAsync(x => (long?)x.AmountMinor, cancellationToken) ?? 0;
        var count = await payments.CountAsync(cancellationToken);

        return new CyberDailyReportView(
            date, total, cash, card, wallet, transfer,
            totalExpenses, cashExpenses, totalRefunds, totalCancelled,
            total - totalRefunds - totalExpenses, count);
    }

    private async Task<CyberShiftView> BuildShiftViewAsync(
        CyberShift shift,
        CancellationToken cancellationToken)
    {
        var cashPayments = await database.Payments.AsNoTracking()
            .Where(x => x.ShiftId == shift.Id && x.PaymentMethod == "Cash")
            .SumAsync(x => (long?)x.AmountMinor, cancellationToken) ?? 0;
        var cashRefunds = await database.Payments.AsNoTracking()
            .Where(x => x.RefundShiftId == shift.Id && x.PaymentMethod == "Cash" && x.RefundedAtUtc != null)
            .SumAsync(x => (long?)x.AmountMinor, cancellationToken) ?? 0;
        var cashExpenses = await database.Expenses.AsNoTracking()
            .Where(x => x.ShiftId == shift.Id && x.PaymentMethod == "Cash")
            .SumAsync(x => (long?)x.AmountMinor, cancellationToken) ?? 0;
        var openedBy = await database.Users.AsNoTracking()
            .Where(x => x.Id == shift.OpenedByUserId)
            .Select(x => x.DisplayName)
            .SingleOrDefaultAsync(cancellationToken);
        var expectedCash = shift.ExpectedCashMinor ??
            checked(shift.OpeningFloatMinor + cashPayments - cashRefunds - cashExpenses);

        return new CyberShiftView(
            shift.Id, shift.OpenShiftKey == 1, openedBy, shift.OpenedAtUtc,
            shift.OpeningFloatMinor, cashPayments, cashRefunds, cashExpenses, expectedCash,
            shift.ClosedAtUtc, shift.CountedCashMinor, shift.CashDifferenceMinor);
    }

    private void WriteAudit(
        CyberUser actor,
        string action,
        string targetType,
        string targetId,
        object details,
        DateTimeOffset now)
    {
        database.AuditEntries.Add(new CyberAuditEntry
        {
            ActorUserId = actor.Id,
            ActorDisplayNameSnapshot = actor.DisplayName,
            Action = action,
            TargetType = targetType,
            TargetId = targetId,
            DetailsJson = JsonSerializer.Serialize(details),
            OccurredAtUtc = now,
            OccurredAtUtcUnixMilliseconds = now.ToUnixTimeMilliseconds()
        });
    }

    private static CyberInvoiceView ToInvoice(CyberPayment payment) => new(
        payment.Id, payment.InvoiceNumber, payment.SessionId, payment.DeviceNameSnapshot,
        payment.SessionStartedAtUtc, payment.SessionEndedAtUtc, payment.ActiveMilliseconds,
        payment.AmountMinor, payment.PaymentMethod, payment.ReceivedMinor, payment.ChangeMinor,
        payment.CashierDisplayNameSnapshot, payment.PaidAtUtc,
        payment.RefundedAtUtc is not null ? "Refunded" :
            payment.CancelledAtUtc is not null ? "Cancelled" : "Paid",
        payment.RefundedAtUtc, payment.RefundReason, payment.CancelledAtUtc, payment.CancellationReason);

    private static string NormalizeMethod(string? paymentMethod) =>
        paymentMethod?.Trim().ToLowerInvariant() switch
        {
            "cash" => "Cash",
            "card" => "Card",
            "wallet" => "Wallet",
            "transfer" => "Transfer",
            _ => throw Invalid("Payment method must be Cash, Card, Wallet, or Transfer.")
        };

    private static CheckoutServiceException Invalid(string message) =>
        new(CheckoutServiceError.InvalidRequest, message);
}
