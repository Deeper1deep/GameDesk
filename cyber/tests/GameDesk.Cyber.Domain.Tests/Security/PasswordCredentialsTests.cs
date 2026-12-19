using GameDesk.Cyber.Domain.Security;

namespace GameDesk.Cyber.Domain.Tests.Security;

public sealed class PasswordCredentialsTests
{
    [Fact]
    public void HashCreatesDifferentSaltedVerifiersForSamePassword()
    {
        var first = PasswordCredentials.Hash("Correct Horse Battery 2026!");
        var second = PasswordCredentials.Hash("Correct Horse Battery 2026!");

        Assert.NotEqual(first, second);
        Assert.StartsWith("v1$pbkdf2-sha256$310000$", first);
        Assert.True(PasswordCredentials.Verify("Correct Horse Battery 2026!", first));
        Assert.True(PasswordCredentials.Verify("Correct Horse Battery 2026!", second));
    }

    [Fact]
    public void WrongPasswordAndMalformedVerifierAreRejected()
    {
        var verifier = PasswordCredentials.Hash("Correct Horse Battery 2026!");

        Assert.False(PasswordCredentials.Verify("wrong password", verifier));
        Assert.False(PasswordCredentials.Verify("Correct Horse Battery 2026!", "not-a-verifier"));
        Assert.False(PasswordCredentials.Verify("", verifier));
    }
}