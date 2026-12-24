# Event-logging schema: working guide

Namespace `event-logging:3`, in every version: 4.x schemas keep it, so it doesn't mean a 3.x schema. The
authority is the XSD installed in Stroom: use `check_events`, which picks the version from the document's
`xsi:schemaLocation` (e.g. `file://event-logging-v4.1.0.xsd`). A new translation writes the version the user chooses
from those this Stroom holds (`draft_translation_mapping` asks, the newest recommended, whatever its major version);
an existing one keeps its own.

## Environments with a fork of the schema

Some environments hold a fork of the event-logging schema in a namespace of their own (e.g.
`file://xml/schema/accounting/events`), with the same elements and a few of its own. Events in it are Events all the
same: every tool reads and writes them, and says which namespace it found.

- The translation tools settle which schema a new translation writes from what the environment's imports and
  templates already write (`schema_version_settled` says so): don't ask the user which namespace to use. Only when
  nothing settles it do they ask, in two steps: which schema first (event-logging:3 or the fork, by namespace), then
  its version, as a fork's versions are its own even where they match event-logging's numbers.
- A schema filter's schema group (e.g. `EVENTS`) only narrows the schemas it may use. The output's own namespace
  and `xsi:schemaLocation` pick the schema, so a group holding both `event-logging:3` and the fork validates either:
  changing namespace never needs the schema filter changed or bypassed.
- Moving a translation to the other namespace means its imports must write that namespace too. Never drop an import
  the environment requires to get there: tell the user which import writes the other namespace instead.

## Shape of one event

```
<Events xmlns="event-logging:3" xsi:schemaLocation="event-logging:3 file://event-logging-vX.Y.Z.xsd" Version="X.Y.Z">
  <Event>
    <EventTime><TimeCreated>2026-09-28T10:00:00.000Z</TimeCreated></EventTime>
    <EventSource>
      <System><Name>...</Name><Environment>...</Environment></System>
      <Generator>...</Generator>
      <Device><HostName>...</HostName><IPAddress>...</IPAddress></Device>
      <!-- optional: Client, Server, User, RunAs, Interactive -->
    </EventSource>
    <EventDetail>
      <TypeId>...</TypeId>               <!-- stable id for this kind of event -->
      <Description>...</Description>
      <!-- exactly one action element, e.g. Authenticate, Authorise, View, Create, Update, Delete,
           Process, Search, Send, Receive, Network, Alert, Import, Export, Install, Uninstall -->
    </EventDetail>
  </Event>
</Events>
```

`Import` and `Export` are a file moved into or out of the system (an upload, a download); `Copy` is duplicating
something within it (a file copied to another folder of the same system).

Element order matters: the XSD is a sequence. A misplaced element fails validation with
"Invalid content was found starting with element X. One of Y is expected", which names the element
that should come next.

## Rules the quality check applies (`check_events`)

- `TimeCreated` is UTC in `yyyy-MM-ddTHH:mm:ss.SSSZ`. `stroom:format-date(value, pattern)` produces it.
- `System/Name`, `System/Environment`, `Generator` and `TypeId` are set.
- `EventSource/Device` identifies the host the event came from.
- `EventSource/Device` is required by the schema. A cloud service's event (an API call, a sign-in, an audit or
  storage log) has no host of its own: its Device has a `Name` (or `Id`) naming the service, from a field of the
  record (e.g. its resource or service field), never the host of the collector that gathered it.
- `EventDetail` holds exactly one action element.
- No empty elements: leave an element out rather than writing it empty (an empty `TimeCreated` fails
  the schema; an empty `HostName` passes it but carries no information).

## Authenticate, the common case

```
<Authenticate>
  <Action>Logon</Action>                 <!-- Logon, Logoff, ChangePassword, ... -->
  <User><Id>alice</Id></User>
  <Outcome><Success>false</Success><Description>Bad password</Description></Outcome>
</Authenticate>
```

`Outcome` is omitted on success in many environments; include `Success=false` with a
`Description` for failures.

## Network, Update and Alert: the other common cases

A firewall's or proxy's connection allowed or denied is `Network`, with the action as its child element
(`Permit`, `Deny`, `Open`, `Close`, `Connect`, ...), not values in `Unknown/Data`:

```
<Network>
  <Deny>                                 <!-- Permit for allowed, Deny for blocked -->
    <Source><Device><IPAddress>203.0.113.45</IPAddress></Device><Port>49822</Port>
            <TransportProtocol>TCP</TransportProtocol></Source>   <!-- TCP, UDP, ICMP, IGMP, Other -->
    <Destination><Device><IPAddress>192.0.2.25</IPAddress></Device><Port>22</Port></Destination>
    <Data Name="rule_id" Value="2003"/>
  </Deny>
</Network>
```

In a mapping: `EventDetail/Network/Deny/Source/Device/IPAddress`, `.../Source/Port`,
`.../Destination/Device/IPAddress`, `.../Destination/Port`, `.../Data` (with `data_name`).

A configuration change is `Update`, the new state under `After` (`Before` for the old):
`EventDetail/Update/After/Configuration/Type` and `.../Configuration/Description`.

A command or program run (sudo, a shell's history, a scheduled job) is `Process`:
`EventDetail/Process/Action` (`Execute`), `.../Process/Type` (`OS`, `Service`, `Application`), `.../Process/Command`
and `.../Process/Arguments`. The account it ran as (sudo's `USER=`) is `EventSource/RunAs/Id`, beside the user who
ran it in `EventSource/User/Id`. `Authorise` is for a permission granted or refused on an object (a role, a file's
access), not for a command a user was allowed to run.

A member added to or removed from a group (a team, a role group, a distribution list) is `Authorise`: the member is
the object, `EventDetail/Authorise/User/...` (one per member), and the group goes under
`EventDetail/Authorise/AddGroups/Group/...` (`RemoveGroups` for a removal), with `EventDetail/Authorise/Action`
`Modify`. `Authorise/Group` is for a group that is itself the object granted or refused something.

A health or status message is `Alert`: `EventDetail/Alert/Type` (Vulnerability, IDS, Malware, Network, Change,
Error, Other) and `EventDetail/Alert/Severity` (Info, Minor, Major, Critical).

`Unknown` says what happened isn't known. It is for records no action element describes, not a way round a
schema error in one: `draft_translation_mapping` drafts these elements where the sample's values show them,
and `build_translation_xslt` refuses `allow_unknown` for connections and logons, giving the rules to use.
