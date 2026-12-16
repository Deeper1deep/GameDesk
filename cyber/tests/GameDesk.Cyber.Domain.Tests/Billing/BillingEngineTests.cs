using GameDesk.Cyber.Domain.Billing;

namespace GameDesk.Cyber.Domain.Tests.Billing;

public sealed class BillingEngineTests
{
    private const long Minute = 60_000;
    private static PricingConfig Config(
        RoundingPolicy? rounding = null,
        Money? minimum = null,
        Money? rate = null) =>
        new(rate ?? Money.OfMajor(30), rounding, minimum);

    private static long Charge(long minutes, PricingConfig config) =>
        BillingEngine.SessionCharge(checked(minutes * Minute), config).Minor;

    [Fact]
    public void ThirtyMinutesAtThirtyPerHourIsFifteenPounds() =>
        Assert.Equal(1_500, Charge(30, Config()));

    [Fact]
    public void NinetyMinutesAtThirtyPerHourIsFortyFivePounds() =>
        Assert.Equal(4_500, Charge(90, Config()));

    [Fact]
    public void NearestMinuteAndWholePoundRoundingMatchAndroidVectors()
    {
        var config = Config();
        Assert.Equal(0, BillingEngine.SessionCharge(29_999, config).Minor);
        Assert.Equal(100, BillingEngine.SessionCharge(30_000, config).Minor);
        Assert.Equal(100, BillingEngine.SessionCharge(61_000, config).Minor);
        Assert.Equal(100, BillingEngine.SessionCharge(89_999, config).Minor);
        Assert.Equal(100, BillingEngine.SessionCharge(90_000, config).Minor);
        Assert.Equal(1_500, BillingEngine.SessionCharge(30 * Minute + 29_000, config).Minor);
        Assert.Equal(1_600, BillingEngine.SessionCharge(30 * Minute + 30_000, config).Minor);
        Assert.Equal(1_600, Charge(31, config));
    }

    [Fact]
    public void PerMinuteUpChargesEveryStartedMinute()
    {
        var config = Config(RoundingPolicy.PerMinuteUp);
        Assert.Equal(100, BillingEngine.SessionCharge(1, config).Minor);
        Assert.Equal(100, BillingEngine.SessionCharge(61_000, config).Minor);
        Assert.Equal(1_500, Charge(30, config));
    }

    [Fact]
    public void FifteenThirtyAndSixtyMinuteBucketsMatchAndroidVectors()
    {
        Assert.Equal(800, Charge(15, Config(RoundingPolicy.Up15Minutes)));
        Assert.Equal(1_500, Charge(16, Config(RoundingPolicy.Up15Minutes)));
        Assert.Equal(800, Charge(1, Config(RoundingPolicy.Up15Minutes)));
        Assert.Equal(2_300, Charge(45, Config(RoundingPolicy.Up15Minutes)));

        Assert.Equal(1_500, Charge(30, Config(RoundingPolicy.Up30Minutes)));
        Assert.Equal(3_000, Charge(31, Config(RoundingPolicy.Up30Minutes)));

        Assert.Equal(3_000, Charge(60, Config(RoundingPolicy.Up60Minutes)));
        Assert.Equal(6_000, Charge(61, Config(RoundingPolicy.Up60Minutes)));
    }

    [Fact]
    public void MinimumChargeIsIgnoredWhenNearestBucketRoundsToZero()
    {
        var config = Config(minimum: Money.OfMajor(10));
        Assert.Equal(0, BillingEngine.SessionCharge(20_000, config).Minor);
        Assert.Equal(1_000, BillingEngine.SessionCharge(40_000, config).Minor);
    }

    [Fact]
    public void MinimumChargeRoundsUpToWholePounds()
    {
        var config = Config(minimum: new Money(150));
        Assert.Equal(200, Charge(1, config));
        Assert.Equal(300, Charge(5, config));
        Assert.Equal(1_500, Charge(30, config));
        Assert.Equal(100, BillingEngine.RoundUpToWholePounds(1));
        Assert.Equal(100, BillingEngine.RoundUpToWholePounds(100));
        Assert.Equal(0, BillingEngine.RoundUpToWholePounds(0));
    }

    [Fact]
    public void WholePoundRoundingUsesHalfUp()
    {
        Assert.Equal(3_900, Charge(30, Config(rate: Money.OfMajor(77))));
        Assert.Equal(3_800, Charge(30, Config(rate: Money.OfMajor(76))));
        Assert.Equal(2_300, Charge(30, Config(rate: Money.OfMajor(45))));
        Assert.Equal(0, Charge(1, Config(rate: Money.OfMajor(10))));
    }

    [Fact]
    public void ZeroDurationCostsNothingEvenWithMinimum()
    {
        Assert.Equal(0, BillingEngine.SessionCharge(0, Config(minimum: Money.OfMajor(10))).Minor);
    }

    [Fact]
    public void LongSessionsRemainExact()
    {
        Assert.Equal(78_000, Charge(26 * 60, Config()));
    }

    [Fact]
    public void RejectsNegativeDurationAndInvalidPricing()
    {
        Assert.Throws<ArgumentOutOfRangeException>(() =>
            BillingEngine.SessionCharge(-1, Config()));
        Assert.Throws<ArgumentOutOfRangeException>(() =>
            Config(rate: new Money(-1)));
        Assert.Throws<ArgumentOutOfRangeException>(() =>
            new PricingConfig(Money.Zero, new RoundingPolicy(0, BucketMode.Up)));
    }

    [Fact]
    public void CheckedArithmeticRejectsAbsurdValues()
    {
        Assert.Throws<OverflowException>(() =>
            BillingEngine.SessionCharge(60 * Minute, Config(rate: new Money(3_000_000_000_000))));
        Assert.Throws<OverflowException>(() =>
            BillingEngine.RoundUpToWholePounds(long.MaxValue));
    }

    [Fact]
    public void InvoiceCombinesPlayItemsAndDiscountExactly()
    {
        var items = new[]
        {
            new LineItem(Money.OfMajor(10), 2),
            new LineItem(new Money(1_550), 1)
        };
        var invoice = BillingEngine.BuildInvoice(
            Money.OfMajor(45),
            items,
            Money.OfMajor(5));

        Assert.Equal(3_550, invoice.ItemsTotal.Minor);
        Assert.Equal(8_050, invoice.Subtotal.Minor);
        Assert.Equal(7_550, invoice.Total.Minor);
    }

    [Fact]
    public void InvoiceRejectsDiscountAboveBillAndInvalidLineQuantity()
    {
        Assert.Throws<ArgumentException>(() =>
            BillingEngine.BuildInvoice(Money.OfMajor(10), Array.Empty<LineItem>(), Money.OfMajor(11)));
        Assert.Throws<ArgumentOutOfRangeException>(() =>
            new LineItem(Money.OfMajor(1), 0));
    }
}
