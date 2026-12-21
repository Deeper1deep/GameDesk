using GameDesk.Cyber.Agent.Services;
using Xunit;

namespace GameDesk.Cyber.Agent.Tests;

public sealed class CustomerProfileJournalAclTests
{
    [Fact]
    public void IcaclsAccessDeniedDoesNotPreventJournalReadsOrWrites()
    {
        if (!OperatingSystem.IsWindows())
            return;

        var directory = Path.Combine(Path.GetTempPath(), "GameDeskJournalAclTest-" + Guid.NewGuid().ToString("N"));
        var icaclsCalls = 0;
        try
        {
            var journal = new CustomerProfileJournal(
                directory,
                icaclsExitCodeOverride: (_, _) =>
                {
                    icaclsCalls++;
                    return 5;
                });
            var entry = new CustomerProfileJournalEntry(
                Guid.NewGuid(), Guid.NewGuid(), "GDC_0123456789ab", null, null, 1,
                null, "Provisioning", DateTimeOffset.UtcNow);

            journal.Upsert(entry);

            var saved = Assert.Single(journal.ReadAll());
            Assert.Equal(entry.SessionId, saved.SessionId);
            Assert.True(icaclsCalls >= 6);
        }
        finally
        {
            try { Directory.Delete(directory, recursive: true); }
            catch (IOException) { }
            catch (UnauthorizedAccessException) { }
        }
    }
}
