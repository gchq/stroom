<?xml version='1.0' encoding='UTF-8'?>
<xsl:stylesheet xmlns="event-logging:3" xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:stroom="stroom" xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:mcp="stroom-mcp:functions" version="3.0" xpath-default-namespace="http://www.w3.org/2013/XSL/json" exclude-result-prefixes="stroom xs mcp">
  <!-- Fields of the source no rule reads are logged (WARN, once a stream) to the Error stream: false() to stop it
       (the mapping's log_unmapped_fields) -->
  <xsl:variable name="log_unmapped_fields" as="xs:boolean" select="true()"/>
  <xsl:template match="/">
    <Events Version="4.1.0" xsi:schemaLocation="event-logging:3 file://event-logging-v4.1.0.xsd">
      <xsl:apply-templates select="/array/map | /map/array/map" mode="event"/>
    </Events>
  </xsl:template>
  <xsl:template match="*" mode="event">
    <xsl:variable name="record-no" select="stroom:record-no()"/>
    <xsl:sequence select="$record-no[string(.) = '#']"/>
    <xsl:apply-templates select="*[normalize-space(@key)='events']/*" mode="item">
      <xsl:with-param name="record" select="." tunnel="yes"/>
      <xsl:with-param name="record-no" select="$record-no" tunnel="yes"/>
    </xsl:apply-templates>
    <xsl:call-template name="mcp_unread_fields"/>
  </xsl:template>
  <xsl:template match="*" mode="item">
    <xsl:param name="record-no" tunnel="yes"/>
    <xsl:param name="record" tunnel="yes"/>
    <xsl:variable name="action" select="*[normalize-space(@key)='action'][normalize-space(.)]"/>
    <xsl:choose>
      <xsl:when test="exists(mcp:values($record/*[normalize-space(@key)='host'])[matches(., '^qa-')])">
        <!-- drop: QA traffic: left untranslated on purpose -->
      </xsl:when>
      <xsl:when test="mcp:values($action) = 'HEARTBEAT'">
        <!-- drop: heartbeats are not events: left untranslated on purpose -->
      </xsl:when>
      <xsl:when test="mcp:values($action) = 'LOGIN'">
        <xsl:apply-templates select="." mode="event_type_logon"/>
      </xsl:when>
      <xsl:when test="mcp:values($action) = 'LOGOUT'">
        <xsl:apply-templates select="." mode="event_type_logoff"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:sequence select="stroom:log('WARN', concat('No event mapping matched record ', $record-no, ' (', string-join((concat('host=', string((*[normalize-space(@key)='host'][normalize-space(.)])[1])), concat('action=', string(($action)[1]))), ' | '), ')'))"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- mcp_unread_fields: a field of the record no rule reads, logged once a stream (ignored_fields: left out on
       purpose); called by the rules that translate their records -->
  <xsl:template name="mcp_unread_fields">
    <xsl:if test="$log_unmapped_fields">
      <xsl:for-each select="*[@key][not(normalize-space(@key) = ('action', 'batch', 'events', 'host', 'roles', 'ts', 'user'))][normalize-space(string(.))]">
        <xsl:variable name="mcp_unread" select="concat('mcp-unread:', @key)"/>
        <xsl:if test="not(string(stroom:get($mcp_unread)))">
          <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
          <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', @key, ' (map it, or list it in ignored_fields to leave it out)'))"/>
        </xsl:if>
      </xsl:for-each>
    </xsl:if>
  </xsl:template>
  <!-- Rule 'logon': records where action = LOGIN. Writes an Authenticate event (TypeId Authenticate-Logon) from
       action. -->
  <xsl:template match="node()" mode="event_type_logon">
    <xsl:param name="record" tunnel="yes"/>
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Authenticate-Logon</TypeId>
        <Description>A user signed in to the application</Description>
        <Authenticate>
          <Action>Logon</Action>
          <xsl:apply-templates select="." mode="user"/>
          <xsl:sequence select="mcp:data('batch', $record/*[normalize-space(@key)='batch'])"/>
          <xsl:sequence select="mcp:data('action', *[normalize-space(@key)='action'])"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'logoff': records where action = LOGOUT. Writes an Authenticate event (TypeId Authenticate-Logoff) from
       action. -->
  <xsl:template match="node()" mode="event_type_logoff">
    <xsl:param name="record" tunnel="yes"/>
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Authenticate-Logoff</TypeId>
        <Description>A user signed out of the application</Description>
        <Authenticate>
          <Action>Logoff</Action>
          <xsl:apply-templates select="." mode="user"/>
          <xsl:sequence select="mcp:data('batch', $record/*[normalize-space(@key)='batch'])"/>
          <xsl:sequence select="mcp:data('action', *[normalize-space(@key)='action'])"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- event_time: shared by the rules 'logon', 'logoff' -->
  <xsl:template match="node()" mode="event_time">
    <xsl:if test="*[normalize-space(@key)='ts'][normalize-space(.)]">
      <EventTime>
        <TimeCreated>
          <xsl:value-of select="stroom:format-date((let $v := (*[normalize-space(@key)='ts'])[1] return if (normalize-space($v) = '') then '' else replace($v, '^\s*(\S(.*\S)?)\s*$', '$1', 's')), 'yyyy-MM-dd''T''HH:mm:ssX')"/>
        </TimeCreated>
      </EventTime>
    </xsl:if>
  </xsl:template>
  <!-- event_source: shared by the rules 'logon', 'logoff' -->
  <xsl:template match="node()" mode="event_source">
    <xsl:param name="record" tunnel="yes"/>
    <EventSource>
      <System>
        <Name>App</Name>
        <Environment>Eval</Environment>
      </System>
      <Generator>audit</Generator>
      <xsl:if test="$record/*[normalize-space(@key)='host'][normalize-space(.)]">
        <Device>
          <HostName>
            <xsl:value-of select="($record/*[normalize-space(@key)='host'])[1]"/>
          </HostName>
        </Device>
      </xsl:if>
      <xsl:variable name="user" select="*[normalize-space(@key)='user'][normalize-space(.)]"/>
      <xsl:if test="$user or exists((*[normalize-space(@key)='roles'])[normalize-space(.)])">
        <User>
          <xsl:if test="$user">
            <Id>
              <xsl:value-of select="$user[1]"/>
            </Id>
          </xsl:if>
          <xsl:if test="exists((*[normalize-space(@key)='roles'])[normalize-space(.)])">
            <Groups>
              <xsl:for-each select="*[normalize-space(@key)='roles']/*">
                <Group>
                  <Name>
                    <xsl:value-of select="."/>
                  </Name>
                </Group>
              </xsl:for-each>
            </Groups>
          </xsl:if>
        </User>
      </xsl:if>
    </EventSource>
  </xsl:template>
  <!-- user: shared by the rules 'logon', 'logoff' -->
  <xsl:template match="node()" mode="user">
    <xsl:if test="*[normalize-space(@key)='user'][normalize-space(.)]">
      <User>
        <Id>
          <xsl:value-of select="(*[normalize-space(@key)='user'])[1]"/>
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
  <xsl:function name="mcp:values" as="node()*">
    <!-- A field's values: an array's items, or the field itself; blanks left out -->
    <xsl:param name="field" as="node()*"/>
    <xsl:sequence select="$field/(if (self::*:array) then * else .)[normalize-space(.)]"/>
  </xsl:function>
</xsl:stylesheet>
