namespace GameDesk.Cyber.Agent.Models;

public sealed record AgentIdentity(
    Guid DeviceId,
    string DeviceCode,
    string DeviceCredential,
    DateTimeOffset EnrolledAtUtc);