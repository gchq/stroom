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
    <xsl:variable name="action" select="data[normalize-space(@name)='action']/@value[normalize-space(.)]"/>
    <xsl:choose>
      <xsl:when test="$action = 'create'">
        <xsl:apply-templates select="." mode="event_type_create"/>
      </xsl:when>
      <xsl:when test="$action = ('update', 'close', 'reopen')">
        <xsl:apply-templates select="." mode="event_type_change"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:sequence select="stroom:log('WARN', concat('No event mapping matched record ', $record-no, ' (', string-join((concat('action=', string(($action)[1]))), ' | '), ')'))"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- mcp_unread_fields: a field of the record no rule reads, logged once a stream (ignored_fields: left out on
       purpose); called by the rules that translate their records -->
  <xsl:template name="mcp_unread_fields">
    <xsl:if test="$log_unmapped_fields">
      <xsl:for-each select="data[@name][not(normalize-space(@name) = ('action', 'comment', 'priority', 'ticket', 'time', 'user'))][descendant-or-self::data/@value[normalize-space(.)]]">
        <xsl:variable name="mcp_unread" select="concat('mcp-unread:', @name)"/>
        <xsl:if test="not(string(stroom:get($mcp_unread)))">
          <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
          <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', @name, ' (map it, or list it in ignored_fields to leave it out)'))"/>
        </xsl:if>
      </xsl:for-each>
    </xsl:if>
  </xsl:template>
  <!-- Rule 'create': records where action = create. Writes a Create event (TypeId Create-Ticket) from comment,
       action, ticket, priority. -->
  <xsl:template match="node()" mode="event_type_create">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Create-Ticket</TypeId>
        <Description>
          <xsl:value-of select="if (data[normalize-space(@name)='comment']/@value[normalize-space(.)]) then replace((data[normalize-space(@name)='comment']/@value)[1], '&quot;&quot;', '&quot;') else 'A ticket was opened'"/>
        </Description>
        <Create>
          <Object>
            <Type>Ticket</Type>
            <xsl:if test="data[normalize-space(@name)='ticket']/@value[normalize-space(.)]">
              <Id>
                <xsl:value-of select="(data[normalize-space(@name)='ticket']/@value)[1]"/>
              </Id>
            </xsl:if>
          </Object>
          <xsl:sequence select="mcp:data('action', data[normalize-space(@name)='action']/@value)"/>
          <xsl:sequence select="mcp:data('priority', data[normalize-space(@name)='priority']/@value)"/>
        </Create>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'change': records where action in update, close, reopen. Writes an Update event (TypeId Update-Ticket)
       from comment, ticket, action, priority. -->
  <xsl:template match="node()" mode="event_type_change">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>Update-Ticket</TypeId>
        <Description>
          <xsl:value-of select="if (data[normalize-space(@name)='comment']/@value[normalize-space(.)]) then replace((data[normalize-space(@name)='comment']/@value)[1], '&quot;&quot;', '&quot;') else 'A ticket was changed'"/>
        </Description>
        <Update>
          <After>
            <Object>
              <Type>Ticket</Type>
              <xsl:if test="data[normalize-space(@name)='ticket']/@value[normalize-space(.)]">
                <Id>
                  <xsl:value-of select="(data[normalize-space(@name)='ticket']/@value)[1]"/>
                </Id>
              </xsl:if>
            </Object>
          </After>
          <xsl:sequence select="mcp:data('action', data[normalize-space(@name)='action']/@value)"/>
          <xsl:sequence select="mcp:data('priority', data[normalize-space(@name)='priority']/@value)"/>
        </Update>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- event_time: shared by the rules 'create', 'change' -->
  <xsl:template match="node()" mode="event_time">
    <xsl:if test="data[normalize-space(@name)='time']/@value[normalize-space(.)]">
      <EventTime>
        <TimeCreated>
          <xsl:value-of select="stroom:format-date((let $v := (data[normalize-space(@name)='time']/@value)[1] return if (normalize-space($v) = '') then '' else replace($v, '^\s*(\S(.*\S)?)\s*$', '$1', 's')), 'yyyy-MM-dd''T''HH:mm:ssX')"/>
        </TimeCreated>
      </EventTime>
    </xsl:if>
  </xsl:template>
  <!-- event_source: shared by the rules 'create', 'change' -->
  <xsl:template match="node()" mode="event_source">
    <EventSource>
      <System>
        <Name>Service Desk</Name>
        <Environment>Eval</Environment>
      </System>
      <Generator>service-desk-export</Generator>
      <Device>
        <HostName>servicedesk01</HostName>
      </Device>
      <xsl:if test="data[normalize-space(@name)='user']/@value[normalize-space(.)]">
        <User>
          <Id>
            <xsl:value-of select="(data[normalize-space(@name)='user']/@value)[1]"/>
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
</xsl:stylesheet>
