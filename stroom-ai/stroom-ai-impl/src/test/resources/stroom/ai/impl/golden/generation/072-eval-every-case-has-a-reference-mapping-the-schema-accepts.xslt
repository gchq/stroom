<?xml version='1.0' encoding='UTF-8'?>
<xsl:stylesheet xmlns="event-logging:3" xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:stroom="stroom" xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:mcp="stroom-mcp:functions" version="3.0" xpath-default-namespace="http://www.w3.org/2013/XSL/json" exclude-result-prefixes="stroom xs mcp">
  <!-- Fields of the source no rule reads are logged (WARN, once a stream) to the Error stream: false() to stop it
       (the mapping's log_unmapped_fields) -->
  <xsl:variable name="log_unmapped_fields" as="xs:boolean" select="true()"/>
  <xsl:template match="/">
    <Events Version="4.1.0" xsi:schemaLocation="event-logging:3 file://event-logging-v4.1.0.xsd">
      <xsl:apply-templates select="/map/map" mode="event"/>
    </Events>
  </xsl:template>
  <xsl:template match="*" mode="event">
    <xsl:variable name="record-no" select="stroom:record-no()"/>
    <xsl:sequence select="$record-no[string(.) = '#']"/>
    <!-- Fields of the record no rule reads are logged (mcp_unread_fields) -->
    <xsl:call-template name="mcp_unread_fields"/>
    <xsl:variable name="event_action" select="*[normalize-space(@key)='event']/*[normalize-space(@key)='action'][normalize-space(.)]"/>
    <xsl:choose>
      <xsl:when test="mcp:values($event_action) = 'user-login'">
        <xsl:apply-templates select="." mode="event_type_logon"/>
      </xsl:when>
      <xsl:when test="mcp:values($event_action) = 'file-delete'">
        <xsl:apply-templates select="." mode="event_type_file_delete"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:sequence select="stroom:log('WARN', concat('No event mapping matched record ', $record-no, ' (', string-join((concat('event.action=', string(($event_action)[1]))), ' | '), ')'))"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- mcp_unread_fields: a field of the record no rule reads, logged once a stream (ignored_fields: left out on
       purpose); called by the rules that translate their records -->
  <xsl:template name="mcp_unread_fields">
    <xsl:if test="$log_unmapped_fields">
      <xsl:for-each select="*[@key][not(normalize-space(@key) = ('@timestamp', 'action', 'event', 'file', 'host', 'ip', 'name', 'outcome', 'path', 'source', 'user'))][normalize-space(string(.))]">
        <xsl:variable name="mcp_unread" select="concat('mcp-unread:', @key)"/>
        <xsl:if test="not(string(stroom:get($mcp_unread)))">
          <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
          <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', @key, ' (map it, or list it in ignored_fields to leave it out)'))"/>
        </xsl:if>
      </xsl:for-each>
      <xsl:variable name="mcp_record" select="."/>
      <xsl:variable name="mcp_read" as="xs:string*" select="('@timestamp', 'event.action', 'event.outcome', 'file.name', 'file.path', 'host.name', 'source.ip', 'user.name')"/>
      <xsl:for-each select="*[normalize-space(@key) = ('event', 'file', 'host', 'source', 'user')]//*[not(*)][normalize-space(.)]">
        <xsl:variable name="mcp_path" select="replace(string-join(for $k in ancestor-or-self::*[@key][. &gt;&gt; $mcp_record]/normalize-space(@key) return if ($k = '' or contains($k, '.') or contains($k, '/') or starts-with($k, '[') or contains($k, &quot;['&quot;)) then concat(&quot;['&quot;, replace($k, &quot;'&quot;, &quot;''&quot;), &quot;']&quot;) else concat('.', $k), ''), '^\.', '')"/>
        <xsl:if test="not(some $read in $mcp_read satisfies ($mcp_path = $read or starts-with($mcp_path, concat($read, '.')) or starts-with($mcp_path, concat($read, &quot;['&quot;))))">
          <xsl:variable name="mcp_unread" select="concat('mcp-unread:', $mcp_path)"/>
          <xsl:if test="not(string(stroom:get($mcp_unread)))">
            <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
            <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', $mcp_path, ' (map it, or list it in ignored_fields to leave it out)'))"/>
          </xsl:if>
        </xsl:if>
      </xsl:for-each>
    </xsl:if>
  </xsl:template>
  <!-- Rule 'logon': records where event.action = user-login. Writes an Authenticate event (TypeId Authenticate-Logon)
       from event.action, user.name, event.outcome. -->
  <xsl:template match="node()" mode="event_type_logon">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Authenticate-Logon</TypeId>
        <Description>A user signed in</Description>
        <Authenticate>
          <Action>Logon</Action>
          <xsl:if test="*[normalize-space(@key)='user']/*[normalize-space(@key)='name'][normalize-space(.)]">
            <User>
              <Id>
                <xsl:value-of select="(*[normalize-space(@key)='user']/*[normalize-space(@key)='name'])[1]"/>
              </Id>
            </User>
          </xsl:if>
          <xsl:if test="(*[normalize-space(@key)='event']/*[normalize-space(@key)='outcome'])[1] = ('success', 'failure')">
            <Outcome>
              <Success>
                <xsl:value-of select="if ((*[normalize-space(@key)='event']/*[normalize-space(@key)='outcome'])[1] = 'success') then 'true' else 'false'"/>
              </Success>
            </Outcome>
          </xsl:if>
          <xsl:sequence select="mcp:data('action', *[normalize-space(@key)='event']/*[normalize-space(@key)='action'])"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'file-delete': records where event.action = file-delete. Writes a Delete event (TypeId Delete-File) from
       event.action, file.path, file.name. -->
  <xsl:template match="node()" mode="event_type_file_delete">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Delete-File</TypeId>
        <Description>A file was deleted</Description>
        <Delete>
          <Object>
            <Type>File</Type>
            <xsl:if test="*[normalize-space(@key)='file']/*[normalize-space(@key)='path'][normalize-space(.)]">
              <Id>
                <xsl:value-of select="(*[normalize-space(@key)='file']/*[normalize-space(@key)='path'])[1]"/>
              </Id>
            </xsl:if>
            <xsl:if test="*[normalize-space(@key)='file']/*[normalize-space(@key)='name'][normalize-space(.)]">
              <Name>
                <xsl:value-of select="(*[normalize-space(@key)='file']/*[normalize-space(@key)='name'])[1]"/>
              </Name>
            </xsl:if>
          </Object>
          <xsl:sequence select="mcp:data('action', *[normalize-space(@key)='event']/*[normalize-space(@key)='action'])"/>
        </Delete>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- event_time: shared by the rules 'logon', 'file-delete' -->
  <xsl:template match="node()" mode="event_time">
    <xsl:if test="*[normalize-space(@key)='@timestamp'][normalize-space(.)]">
      <EventTime>
        <TimeCreated>
          <xsl:value-of select="stroom:format-date((let $v := (*[normalize-space(@key)='@timestamp'])[1] return if (normalize-space($v) = '') then '' else replace($v, '^\s*(\S(.*\S)?)\s*$', '$1', 's')), 'yyyy-MM-dd''T''HH:mm:ss.SSSX')"/>
        </TimeCreated>
      </EventTime>
    </xsl:if>
  </xsl:template>
  <!-- event_source: shared by the rules 'logon', 'file-delete' -->
  <xsl:template match="node()" mode="event_source">
    <EventSource>
      <System>
        <Name>Endpoint Agent</Name>
        <Environment>Eval</Environment>
      </System>
      <Generator>ecs-shipper</Generator>
      <xsl:if test="*[normalize-space(@key)='host']/*[normalize-space(@key)='name'][normalize-space(.)]">
        <Device>
          <HostName>
            <xsl:value-of select="(*[normalize-space(@key)='host']/*[normalize-space(@key)='name'])[1]"/>
          </HostName>
        </Device>
      </xsl:if>
      <xsl:if test="*[normalize-space(@key)='source']/*[normalize-space(@key)='ip'][normalize-space(.)]">
        <Client>
          <IPAddress>
            <xsl:value-of select="(*[normalize-space(@key)='source']/*[normalize-space(@key)='ip'])[1]"/>
          </IPAddress>
        </Client>
      </xsl:if>
      <xsl:if test="*[normalize-space(@key)='user']/*[normalize-space(@key)='name'][normalize-space(.)]">
        <User>
          <Id>
            <xsl:value-of select="(*[normalize-space(@key)='user']/*[normalize-space(@key)='name'])[1]"/>
          </Id>
        </User>
      </xsl:if>
    </EventSource>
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
