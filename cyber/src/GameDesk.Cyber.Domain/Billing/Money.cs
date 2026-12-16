namespace GameDesk.Cyber.Domain.Billing;

/// <summary>
/// Exact money representation in minor units. For EGP, one major unit is 100 piastres.
/// Floating-point arithmetic is deliberately not used for financial values.
/// </summary>
public readonly record struct Money(long Minor) : IComparable<Money>
{
    public const long MinorPerMajor = 100;
    public static Money Zero => new(0);

    public bool IsNegative => Minor < 0;
    public bool IsZero => Minor == 0;

    public static Money OfMajor(long major) =>
        new(checked(major * MinorPerMajor));

    public int CompareTo(Money other) => Minor.CompareTo(other.Minor);

    public static Money operator +(Money left, Money right) =>
        new(checked(left.Minor + right.Minor));

    public static Money operator -(Money left, Money right) =>
        new(checked(left.Minor - right.Minor));

    public static Money operator *(Money value, int quantity) =>
        new(checked(value.Minor * quantity));
}
