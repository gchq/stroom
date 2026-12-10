<?xml version='1.0' encoding='UTF-8'?>
<xsl:stylesheet xmlns="event-logging:3" xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:stroom="stroom" xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:mcp="stroom-mcp:functions" version="3.0" xpath-default-namespace="http://schemas.microsoft.com/win/2004/08/events/event" exclude-result-prefixes="stroom xs mcp">
  <xsl:variable name="event_data_data_name_logon_type_to_logon_type" as="map(xs:string, xs:string)">
    <xsl:map>
      <xsl:map-entry key="'2'" select="'Interactive'"/>
      <xsl:map-entry key="'3'" select="'Network'"/>
      <xsl:map-entry key="'4'" select="'Batch'"/>
      <xsl:map-entry key="'5'" select="'Service'"/>
      <xsl:map-entry key="'10'" select="'RemoteInteractive'"/>
      <xsl:map-entry key="'11'" select="'CachedInteractive'"/>
    </xsl:map>
  </xsl:variable>
  <xsl:template match="/">
    <Events Version="4.1.0" xsi:schemaLocation="event-logging:3 file://event-logging-v4.1.0.xsd">
      <xsl:apply-templates select="*/Event" mode="event"/>
    </Events>
  </xsl:template>
  <xsl:template match="*" mode="event">
    <xsl:variable name="record-no" select="stroom:record-no()"/>
    <xsl:variable name="system_event_id" select="(System/EventID)[normalize-space(.)][not(normalize-space(.) = ('-'))]"/>
    <xsl:sequence select="$record-no[string(.) = '#']"/>
    <xsl:choose>
      <xsl:when test="$system_event_id = '4624'">
        <xsl:apply-templates select="." mode="event_type_logon"/>
      </xsl:when>
      <xsl:when test="$system_event_id = '4625'">
        <xsl:apply-templates select="." mode="event_type_failed_logon"/>
      </xsl:when>
      <xsl:when test="$system_event_id = '4634'">
        <xsl:apply-templates select="." mode="event_type_logoff"/>
      </xsl:when>
      <xsl:when test="$system_event_id = '4672'">
        <xsl:apply-templates select="." mode="event_type_special_privileges"/>
      </xsl:when>
      <xsl:when test="$system_event_id = '4740'">
        <xsl:apply-templates select="." mode="event_type_account_locked"/>
      </xsl:when>
      <xsl:when test="$system_event_id = '4720'">
        <xsl:apply-templates select="." mode="event_type_account_created"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:sequence select="stroom:log('WARN', concat('No event mapping matched record ', $record-no, ' (', string-join((concat('System/EventID=', string(($system_event_id)[1]))), ' | '), ')'))"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- Rule 'logon': records where System/EventID = 4624. Writes an Authenticate event (TypeId Authenticate-Logon)
       from System/EventID, EventData/Data[@Name='TargetUserName'], EventData/Data[@Name='IpAddress'],
       EventData/Data[@Name='TargetDomainName'], EventData/Data[@Name='LogonType']. -->
  <xsl:template match="node()" mode="event_type_logon">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Authenticate-Logon</TypeId>
        <Description>An account was successfully logged on</Description>
        <Authenticate>
          <Action>Logon</Action>
          <xsl:apply-templates select="." mode="logon_type"/>
          <xsl:apply-templates select="." mode="authenticate_user"/>
          <xsl:sequence select="mcp:data('EventID', System/EventID)"/>
          <xsl:sequence select="mcp:data('LogonType', EventData/Data[@Name='LogonType'])"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'failed logon': records where System/EventID = 4625. Writes an Authenticate event (TypeId
       Authenticate-FailedLogon) from System/EventID, EventData/Data[@Name='TargetUserName'],
       EventData/Data[@Name='IpAddress'], EventData/Data[@Name='TargetDomainName'],
       EventData/Data[@Name='LogonType'], EventData/Data[@Name='FailureReason']. -->
  <xsl:template match="node()" mode="event_type_failed_logon">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Authenticate-FailedLogon</TypeId>
        <Description>An account failed to log on</Description>
        <Authenticate>
          <Action>Logon</Action>
          <xsl:apply-templates select="." mode="logon_type"/>
          <xsl:apply-templates select="." mode="authenticate_user"/>
          <Outcome>
            <Success>false</Success>
            <xsl:if test="(EventData/Data[@Name='FailureReason'])[normalize-space(.)][not(normalize-space(.) = ('-'))]">
              <Description>
                <xsl:value-of select="(EventData/Data[@Name='FailureReason'])[1]"/>
              </Description>
            </xsl:if>
          </Outcome>
          <xsl:sequence select="mcp:data('EventID', System/EventID)"/>
          <xsl:sequence select="mcp:data('LogonType', EventData/Data[@Name='LogonType'])"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'logoff': records where System/EventID = 4634. Writes an Authenticate event (TypeId Authenticate-Logoff)
       from System/EventID, EventData/Data[@Name='TargetUserName']. -->
  <xsl:template match="node()" mode="event_type_logoff">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <EventSource>
        <xsl:apply-templates select="." mode="system"/>
        <xsl:apply-templates select="." mode="generator"/>
        <xsl:apply-templates select="." mode="device"/>
        <xsl:apply-templates select="." mode="user"/>
      </EventSource>
      <EventDetail>
        <TypeId>Authenticate-Logoff</TypeId>
        <Description>An account was logged off</Description>
        <Authenticate>
          <Action>Logoff</Action>
          <xsl:apply-templates select="." mode="event_detail_authenticate_user"/>
          <xsl:sequence select="mcp:data('EventID', System/EventID)"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'special privileges': records where System/EventID = 4672. Writes an Authenticate event (TypeId
       Authenticate-SpecialPrivileges) from System/EventID, EventData/Data[@Name='SubjectUserName'],
       EventData/Data[@Name='PrivilegeList']. -->
  <xsl:template match="node()" mode="event_type_special_privileges">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source_2"/>
      <EventDetail>
        <TypeId>Authenticate-SpecialPrivileges</TypeId>
        <Description>Special privileges assigned to new logon</Description>
        <Authenticate>
          <Action>ElevatePrivilege</Action>
          <xsl:if test="(EventData/Data[@Name='SubjectUserName'])[normalize-space(.)][not(normalize-space(.) = ('-'))]">
            <User>
              <Id>
                <xsl:value-of select="(EventData/Data[@Name='SubjectUserName'])[1]"/>
              </Id>
            </User>
          </xsl:if>
          <xsl:sequence select="mcp:data('EventID', System/EventID)"/>
          <xsl:sequence select="mcp:data('privileges', EventData/Data[@Name='PrivilegeList'])"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'account locked': records where System/EventID = 4740. Writes an Authenticate event (TypeId
       Lock-UserAccount) from System/EventID, EventData/Data[@Name='SubjectUserName'],
       EventData/Data[@Name='TargetUserName']. -->
  <xsl:template match="node()" mode="event_type_account_locked">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source_2"/>
      <EventDetail>
        <TypeId>Lock-UserAccount</TypeId>
        <Description>A user account was locked out</Description>
        <Authenticate>
          <Action>AccountLock</Action>
          <xsl:apply-templates select="." mode="event_detail_authenticate_user"/>
          <xsl:sequence select="mcp:data('EventID', System/EventID)"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'account created': records where System/EventID = 4720. Writes a Create event (TypeId Create-UserAccount)
       from System/EventID, EventData/Data[@Name='SubjectUserName'], EventData/Data[@Name='TargetUserName'],
       EventData/Data[@Name='TargetDomainName']. -->
  <xsl:template match="node()" mode="event_type_account_created">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source_2"/>
      <EventDetail>
        <TypeId>Create-UserAccount</TypeId>
        <Description>A user account was created</Description>
        <xsl:if test="(EventData/Data[@Name='TargetUserName'])[normalize-space(.)][not(normalize-space(.) = ('-'))] or (EventData/Data[@Name='TargetDomainName'])[normalize-space(.)][not(normalize-space(.) = ('-'))] or (System/EventID)[normalize-space(.)][not(normalize-space(.) = ('-'))]">
          <Create>
            <xsl:apply-templates select="." mode="authenticate_user"/>
            <xsl:sequence select="mcp:data('EventID', System/EventID)"/>
          </Create>
        </xsl:if>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- event_time: shared by the rules 'logon', 'failed logon', 'logoff', 'special privileges', 'account locked',
       'account created' -->
  <xsl:template match="node()" mode="event_time">
    <xsl:variable name="event_time_time_created" select="(replace(System/TimeCreated/@SystemTime, '(\.\d{3})\d*Z$', '$1Z'))[normalize-space(.)][not(normalize-space(.) = ('-'))]"/>
    <xsl:if test="exists($event_time_time_created)">
      <EventTime>
        <TimeCreated>
          <xsl:if test="count($event_time_time_created) gt 1">
            <xsl:sequence select="stroom:log('WARN', concat('Several values (', count($event_time_time_created), ') for ', 'EventTime/TimeCreated, only the first written (repeat: true writes each): record ', stroom:record-no()))"/>
          </xsl:if>
          <xsl:value-of select="stroom:format-date((let $v := $event_time_time_created[1] return if (normalize-space($v) = '') then '' else replace($v, '^\s*(\S(.*\S)?)\s*$', '$1', 's')), 'yyyy-MM-dd''T''HH:mm:ss.SSSX')"/>
        </TimeCreated>
      </EventTime>
    </xsl:if>
  </xsl:template>
  <!-- event_source: shared by the rules 'logon', 'failed logon' -->
  <xsl:template match="node()" mode="event_source">
    <EventSource>
      <xsl:apply-templates select="." mode="system"/>
      <xsl:apply-templates select="." mode="generator"/>
      <xsl:apply-templates select="." mode="device"/>
      <xsl:if test="(EventData/Data[@Name='IpAddress'])[normalize-space(.)][not(normalize-space(.) = ('-'))]">
        <Client>
          <IPAddress>
            <xsl:value-of select="(EventData/Data[@Name='IpAddress'])[1]"/>
          </IPAddress>
        </Client>
      </xsl:if>
      <xsl:apply-templates select="." mode="user"/>
    </EventSource>
  </xsl:template>
  <!-- system: shared by the rules 'logon', 'failed logon', 'logoff', 'special privileges', 'account locked', 'account
       created' -->
  <xsl:template match="node()" mode="system">
    <System>
      <Name>Active Directory</Name>
      <Environment>Eval</Environment>
    </System>
  </xsl:template>
  <!-- generator: shared by the rules 'logon', 'failed logon', 'logoff', 'special privileges', 'account locked',
       'account created' -->
  <xsl:template match="node()" mode="generator">
    <xsl:if test="(System/Provider/@Name)[normalize-space(.)][not(normalize-space(.) = ('-'))]">
      <Generator>
        <xsl:value-of select="(System/Provider/@Name)[1]"/>
      </Generator>
    </xsl:if>
  </xsl:template>
  <!-- device: shared by the rules 'logon', 'failed logon', 'logoff', 'special privileges', 'account locked', 'account
       created' -->
  <xsl:template match="node()" mode="device">
    <xsl:if test="(System/Computer)[normalize-space(.)][not(normalize-space(.) = ('-'))]">
      <Device>
        <HostName>
          <xsl:value-of select="(System/Computer)[1]"/>
        </HostName>
      </Device>
    </xsl:if>
  </xsl:template>
  <!-- user: shared by the rules 'logon', 'failed logon', 'logoff' -->
  <xsl:template match="node()" mode="user">
    <xsl:if test="(EventData/Data[@Name='TargetUserName'])[normalize-space(.)][not(normalize-space(.) = ('-'))]">
      <User>
        <Id>
          <xsl:value-of select="(EventData/Data[@Name='TargetUserName'])[1]"/>
        </Id>
      </User>
    </xsl:if>
  </xsl:template>
  <!-- logon_type: shared by the rules 'logon', 'failed logon' -->
  <xsl:template match="node()" mode="logon_type">
    <LogonType>
      <xsl:value-of select="($event_data_data_name_logon_type_to_logon_type?((EventData/Data[@Name='LogonType'])[1]), 'Other')[1]"/>
    </LogonType>
  </xsl:template>
  <!-- authenticate_user: shared by the rules 'logon', 'failed logon', 'account created' -->
  <xsl:template match="node()" mode="authenticate_user">
    <xsl:variable name="event_data_data_name_target_domain_name" select="(EventData/Data[@Name='TargetDomainName'])[normalize-space(.)][not(normalize-space(.) = ('-'))]"/>
    <xsl:if test="(EventData/Data[@Name='TargetUserName'])[normalize-space(.)][not(normalize-space(.) = ('-'))] or $event_data_data_name_target_domain_name">
      <User>
        <xsl:apply-templates select="." mode="id"/>
        <xsl:if test="$event_data_data_name_target_domain_name">
          <Domain>
            <xsl:value-of select="$event_data_data_name_target_domain_name[1]"/>
          </Domain>
        </xsl:if>
      </User>
    </xsl:if>
  </xsl:template>
  <!-- id: shared by the rules 'logon', 'failed logon', 'logoff', 'account locked', 'account created' -->
  <xsl:template match="node()" mode="id">
    <xsl:if test="(EventData/Data[@Name='TargetUserName'])[normalize-space(.)][not(normalize-space(.) = ('-'))]">
      <Id>
        <xsl:value-of select="(EventData/Data[@Name='TargetUserName'])[1]"/>
      </Id>
    </xsl:if>
  </xsl:template>
  <!-- event_detail_authenticate_user: shared by the rules 'logoff', 'account locked' -->
  <xsl:template match="node()" mode="event_detail_authenticate_user">
    <xsl:if test="(EventData/Data[@Name='TargetUserName'])[normalize-space(.)][not(normalize-space(.) = ('-'))]">
      <User>
        <xsl:apply-templates select="." mode="id"/>
      </User>
    </xsl:if>
  </xsl:template>
  <!-- event_source_2: shared by the rules 'special privileges', 'account locked', 'account created' -->
  <xsl:template match="node()" mode="event_source_2">
    <EventSource>
      <xsl:apply-templates select="." mode="system"/>
      <xsl:apply-templates select="." mode="generator"/>
      <xsl:apply-templates select="." mode="device"/>
      <xsl:if test="(EventData/Data[@Name='SubjectUserName'])[normalize-space(.)][not(normalize-space(.) = ('-'))]">
        <User>
          <Id>
            <xsl:value-of select="(EventData/Data[@Name='SubjectUserName'])[1]"/>
          </Id>
        </User>
      </xsl:if>
    </EventSource>
  </xsl:template>
  <xsl:function name="mcp:data" as="element()?">
    <!-- A Data entry, Name and Value, when the value is present (not blank, nor -) -->
    <xsl:param name="name" as="xs:string"/>
    <xsl:param name="value" as="item()*"/>
    <xsl:if test="exists($value[normalize-space(.)][not(normalize-space(.) = ('-'))])">
      <Data Name="{$name}" Value="{$value[1]}"/>
    </xsl:if>
  </xsl:function>
</xsl:stylesheet>
