<?xml version='1.0' encoding='UTF-8'?>
<xsl:stylesheet xmlns="event-logging:3" xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:stroom="stroom" xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:mcp="stroom-mcp:functions" version="3.0" xpath-default-namespace="records:2" exclude-result-prefixes="stroom xs mcp">
  <!-- Fields of the source no rule reads are logged (WARN, once a stream) to the Error stream: false() to stop it
       (the mapping's log_unmapped_fields) -->
  <xsl:variable name="log_unmapped_fields" as="xs:boolean" select="true()"/>
  <xsl:template match="records">
    <Events Version="4.1.0" xsi:schemaLocation="event-logging:3 file://event-logging-v4.1.0.xsd">
      <xsl:apply-templates select="record" mode="event"/>
    </Events>
  </xsl:template>
  <xsl:template match="*" mode="event">
    <xsl:variable name="record-no" select="stroom:record-no()"/>
    <xsl:sequence select="$record-no[string(.) = '#']"/>
    <!-- Fields of the record no rule reads are logged (mcp_unread_fields) -->
    <xsl:call-template name="mcp_unread_fields"/>
    <xsl:variable name="evt" select="data[normalize-space(@name)='evt']/@value[normalize-space(.)]"/>
    <xsl:choose>
      <xsl:when test="$evt = '4624'">
        <xsl:apply-templates select="." mode="event_type_4624"/>
      </xsl:when>
      <xsl:when test="$evt = '4625'">
        <xsl:apply-templates select="." mode="event_type_4625"/>
      </xsl:when>
      <xsl:when test="$evt = '4634'">
        <xsl:apply-templates select="." mode="event_type_4634"/>
      </xsl:when>
      <xsl:when test="$evt = '4648'">
        <xsl:apply-templates select="." mode="event_type_4648"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:apply-templates select="." mode="event_type_other"/>
        <xsl:call-template name="mcp_log_kind">
          <xsl:with-param name="group" select="concat('other|', string-join((string(($evt)[1])), '|'))"/>
          <xsl:with-param name="line" select="concat('Caught by rule ''other'': record ', $record-no, ' (', string-join((concat('evt=', string(($evt)[1]))), ' | '), ')')"/>
        </xsl:call-template>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- mcp_unread_fields: a field of the record no rule reads, logged once a stream (ignored_fields: left out on
       purpose); called by the rules that translate their records -->
  <xsl:template name="mcp_unread_fields">
    <xsl:if test="$log_unmapped_fields">
      <xsl:for-each select="data[@name][not(normalize-space(@name) = ('evt', 'host', 'res', 'src', 'ts', 'usr'))][descendant-or-self::data/@value[normalize-space(.)]]">
        <xsl:variable name="mcp_unread" select="concat('mcp-unread:', @name)"/>
        <xsl:if test="not(string(stroom:get($mcp_unread)))">
          <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
          <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', @name, ' (map it, or list it in ignored_fields to leave it out)'))"/>
        </xsl:if>
      </xsl:for-each>
    </xsl:if>
  </xsl:template>
  <!-- mcp_log_kind: a record a rule keeps as Unknown on purpose, or a catch-all rule takes, logged once a stream for
       each kind (the rule and the values the rules test) -->
  <xsl:template name="mcp_log_kind">
    <xsl:param name="group"/>
    <xsl:param name="line"/>
    <xsl:if test="not(string(stroom:get(concat('mcp-kind:', $group))))">
      <xsl:value-of select="stroom:put(concat('mcp-kind:', $group), 'y')"/>
      <xsl:sequence select="stroom:log('INFO', $line)"/>
    </xsl:if>
  </xsl:template>
  <!-- Rule '4624': records where evt = 4624. Writes an Authenticate event (TypeId Logon) from usr, res. -->
  <xsl:template match="node()" mode="event_type_4624">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Logon</TypeId>
        <Description>An account logged on</Description>
        <Authenticate>
          <Action>Logon</Action>
          <xsl:apply-templates select="." mode="user"/>
          <Outcome>
            <Success>true</Success>
          </Outcome>
          <xsl:sequence select="mcp:data('res', data[normalize-space(@name)='res']/@value)"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule '4625': records where evt = 4625. Writes an Authenticate event (TypeId Logon failed) from usr, res. -->
  <xsl:template match="node()" mode="event_type_4625">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Logon failed</TypeId>
        <Description>An account failed to log on</Description>
        <Authenticate>
          <Action>Logon</Action>
          <xsl:apply-templates select="." mode="user"/>
          <Outcome>
            <Success>false</Success>
          </Outcome>
          <xsl:sequence select="mcp:data('res', data[normalize-space(@name)='res']/@value)"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule '4634': records where evt = 4634. Writes an Authenticate event (TypeId Logoff) from usr, res. -->
  <xsl:template match="node()" mode="event_type_4634">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Logoff</TypeId>
        <Description>An account logged off</Description>
        <Authenticate>
          <Action>Logoff</Action>
          <xsl:apply-templates select="." mode="user"/>
          <xsl:sequence select="mcp:data('res', data[normalize-space(@name)='res']/@value)"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule '4648': records where evt = 4648. Writes an Authenticate event (TypeId Explicit logon) from usr, res. -->
  <xsl:template match="node()" mode="event_type_4648">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Explicit logon</TypeId>
        <Description>A logon with explicit credentials</Description>
        <Authenticate>
          <Action>Logon</Action>
          <xsl:apply-templates select="." mode="user"/>
          <xsl:sequence select="mcp:data('res', data[normalize-space(@name)='res']/@value)"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'other': records no other rule matches. Writes an Unknown event (TypeId Other) from evt, usr, res. -->
  <xsl:template match="node()" mode="event_type_other">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Other</TypeId>
        <Unknown>
          <xsl:sequence select="mcp:data('evt', data[normalize-space(@name)='evt']/@value)"/>
          <xsl:sequence select="mcp:data('usr', data[normalize-space(@name)='usr']/@value)"/>
          <xsl:sequence select="mcp:data('res', data[normalize-space(@name)='res']/@value)"/>
        </Unknown>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- event_time: shared by the rules '4624', '4625', '4634', '4648', 'other' -->
  <xsl:template match="node()" mode="event_time">
    <xsl:if test="data[normalize-space(@name)='ts']/@value[normalize-space(.)]">
      <EventTime>
        <TimeCreated>
          <xsl:value-of select="stroom:format-date((let $v := (data[normalize-space(@name)='ts']/@value)[1] return if (normalize-space($v) = '') then '' else replace($v, '^\s*(\S(.*\S)?)\s*$', '$1', 's')), 'yyyy-MM-dd''T''HH:mm:ssX')"/>
        </TimeCreated>
      </EventTime>
    </xsl:if>
  </xsl:template>
  <!-- event_source: shared by the rules '4624', '4625', '4634', '4648', 'other' -->
  <xsl:template match="node()" mode="event_source">
    <EventSource>
      <System>
        <Name>Acme</Name>
        <Environment>Eval</Environment>
      </System>
      <Generator>Acme directory</Generator>
      <xsl:if test="data[normalize-space(@name)='host']/@value[normalize-space(.)]">
        <Device>
          <HostName>
            <xsl:value-of select="(data[normalize-space(@name)='host']/@value)[1]"/>
          </HostName>
        </Device>
      </xsl:if>
      <xsl:if test="data[normalize-space(@name)='src']/@value[normalize-space(.)]">
        <Client>
          <IPAddress>
            <xsl:value-of select="(data[normalize-space(@name)='src']/@value)[1]"/>
          </IPAddress>
        </Client>
      </xsl:if>
      <xsl:if test="data[normalize-space(@name)='usr']/@value[normalize-space(.)]">
        <User>
          <Id>
            <xsl:value-of select="(data[normalize-space(@name)='usr']/@value)[1]"/>
          </Id>
        </User>
      </xsl:if>
    </EventSource>
  </xsl:template>
  <!-- user: shared by the rules '4624', '4625', '4634', '4648' -->
  <xsl:template match="node()" mode="user">
    <xsl:if test="data[normalize-space(@name)='usr']/@value[normalize-space(.)]">
      <User>
        <Id>
          <xsl:value-of select="(data[normalize-space(@name)='usr']/@value)[1]"/>
        </Id>
      </User>
    </xsl:if>
  </xsl:template>
  <xsl:function name="mcp:data" as="element()?">
    <!-- A Data entry, Name and Value, when the value is present (not blank) -->
    <xsl:param name="name" as="xs:string"/>
    <xsl:param name="value" as="item()*"/>
    <xsl:if test="exists($value[normalize-space(.)])">
      <Data Name="{$name}" Value="{$value[1]}"/>
    </xsl:if>
  </xsl:function>
</xsl:stylesheet>
