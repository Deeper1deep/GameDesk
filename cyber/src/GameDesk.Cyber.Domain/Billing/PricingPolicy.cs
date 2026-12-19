namespace GameDesk.Cyber.Domain.Billing;

public enum BucketMode
{
    Up,
    Nearest
}

/// <summary>
/// Immutable session rounding policy. Existing Android enum names are documented
/// here for compatibility and are not wire values.
/// </summary>
public sealed record RoundingPolicy(long BucketMilliseconds, BucketMode Mode)
{
    public static readonly RoundingPolicy PerMinuteNearest = new(60_000, BucketMode.Nearest);
    public static readonly RoundingPolicy PerMinuteUp = new(60_000, BucketMode.Up);
    public static readonly RoundingPolicy Up15Minutes = new(15 * 60_000, BucketMode.Up);
    public static readonly RoundingPolicy Up30Minutes = new(30 * 60_000, BucketMode.Up);
    public static readonly RoundingPolicy Up60Minutes = new(60 * 60_000, BucketMode.Up);

    public void Validate()
    {
        if (BucketMilliseconds <= 0)
            throw new ArgumentOutOfRangeException(nameof(BucketMilliseconds));
        if (!Enum.IsDefined(Mode))
            throw new ArgumentOutOfRangeException(nameof(Mode));
    }
}

public sealed record PricingConfig
{
    public PricingConfig(Money hourlyRate, RoundingPolicy? rounding = null, Money? minimumCharge = null)
    {
        HourlyRate = hourlyRate;
        Rounding = rounding ?? RoundingPolicy.PerMinuteNearest;
        MinimumCharge = minimumCharge ?? Money.Zero;

        if (HourlyRate.IsNegative)
            throw new ArgumentOutOfRangeException(nameof(hourlyRate));
        if (MinimumCharge.IsNegative)
            throw new ArgumentOutOfRangeException(nameof(minimumCharge));

        Rounding.Validate();
    }

    public Money HourlyRate { get; }
    public RoundingPolicy Rounding { get; }
    public Money MinimumCharge { get; }
}

public sealed record LineItem
{
    public LineItem(Money unitPrice, int quantity)
    {
        if (quantity <= 0)
            throw new ArgumentOutOfRangeException(nameof(quantity));
        if (unitPrice.IsNegative)
            throw new ArgumentOutOfRangeException(nameof(unitPrice));

        UnitPrice = unitPrice;
        Quantity = quantity;
    }

    public Money UnitPrice { get; }
    public int Quantity { get; }
    public Money Total => UnitPrice * Quantity;
}

public sealed record Invoice(Money PlayCharge, Money ItemsTotal, Money Discount)
{
    public Money Subtotal => PlayCharge + ItemsTotal;
    public Money Total => Subtotal - Discount;
}
