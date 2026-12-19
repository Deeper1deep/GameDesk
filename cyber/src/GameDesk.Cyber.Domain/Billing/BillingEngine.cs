namespace GameDesk.Cyber.Domain.Billing;

/// <summary>
/// Pure billing rules ported against the existing Android BillingEngine behavior.
/// Keep exact test vectors in sync with the Kotlin implementation.
/// </summary>
public static class BillingEngine
{
    public const long MillisecondsPerHour = 3_600_000;

    public static long BillableMilliseconds(long activeMilliseconds, RoundingPolicy policy)
    {
        ArgumentNullException.ThrowIfNull(policy);
        policy.Validate();

        if (activeMilliseconds < 0)
            throw new ArgumentOutOfRangeException(nameof(activeMilliseconds));
        if (activeMilliseconds == 0)
            return 0;

        var bucket = policy.BucketMilliseconds;
        long buckets;

        if (policy.Mode == BucketMode.Up)
        {
            // Quotient + remainder avoids negating a potentially large duration.
            var quotient = activeMilliseconds / bucket;
            var remainder = activeMilliseconds % bucket;
            buckets = remainder == 0 ? quotient : checked(quotient + 1);
        }
        else
        {
            var quotient = activeMilliseconds / bucket;
            var remainder = activeMilliseconds % bucket;
            // Nearest bucket, with an exact half-bucket rounded upward.
            var half = bucket / 2;
            buckets = remainder >= half && (bucket % 2 == 0 || remainder > half)
                ? checked(quotient + 1)
                : quotient;
        }

        return checked(buckets * bucket);
    }

    public static Money SessionCharge(long activeMilliseconds, PricingConfig config)
    {
        ArgumentNullException.ThrowIfNull(config);

        var billable = BillableMilliseconds(activeMilliseconds, config.Rounding);
        if (billable == 0)
            return Money.Zero;

        var numerator = checked(config.HourlyRate.Minor * billable);
        var rawMinor = checked(numerator + MillisecondsPerHour / 2) / MillisecondsPerHour;
        var wholePounds = checked((rawMinor + Money.MinorPerMajor / 2) / Money.MinorPerMajor)
            * Money.MinorPerMajor;
        var minimumWholePounds = RoundUpToWholePounds(config.MinimumCharge.Minor);

        return new Money(Math.Max(wholePounds, minimumWholePounds));
    }

    public static long RoundUpToWholePounds(long minor)
    {
        if (minor < 0)
            throw new ArgumentOutOfRangeException(nameof(minor));

        var pounds = minor / Money.MinorPerMajor;
        var remainder = minor % Money.MinorPerMajor == 0 ? 0 : 1;
        return checked(checked(pounds + remainder) * Money.MinorPerMajor);
    }

    public static Invoice BuildInvoice(
        Money playCharge,
        IEnumerable<LineItem> items,
        Money? discount = null)
    {
        ArgumentNullException.ThrowIfNull(items);
        var itemsTotal = items.Aggregate(Money.Zero, (sum, item) => sum + item.Total);
        return BuildInvoice(playCharge, itemsTotal, discount ?? Money.Zero);
    }

    public static Invoice BuildInvoice(
        Money playCharge,
        Money itemsTotal,
        Money? discount = null)
    {
        var effectiveDiscount = discount ?? Money.Zero;

        if (playCharge.IsNegative)
            throw new ArgumentOutOfRangeException(nameof(playCharge));
        if (itemsTotal.IsNegative)
            throw new ArgumentOutOfRangeException(nameof(itemsTotal));
        if (effectiveDiscount.IsNegative)
            throw new ArgumentOutOfRangeException(nameof(discount));
        if (effectiveDiscount.Minor > checked(playCharge.Minor + itemsTotal.Minor))
            throw new ArgumentException("Discount exceeds the bill.", nameof(discount));

        return new Invoice(playCharge, itemsTotal, effectiveDiscount);
    }
}
