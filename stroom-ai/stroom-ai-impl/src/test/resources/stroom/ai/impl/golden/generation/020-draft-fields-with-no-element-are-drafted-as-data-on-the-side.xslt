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
    <xsl:variable name="event" select="data[normalize-space(@name)='event']/@value[normalize-space(.)]"/>
    <xsl:choose>
      <xsl:when test="$event = 'CONNECT'">
        <xsl:apply-templates select="." mode="event_type_connected"/>
      </xsl:when>
      <xsl:when test="$event = 'DISCONNECT'">
        <xsl:apply-templates select="." mode="event_type_closed"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:apply-templates select="." mode="event_type_other"/>
        <xsl:call-template name="mcp_log_kind">
          <xsl:with-param name="group" select="concat('other|', string-join((string(($event)[1])), '|'))"/>
          <xsl:with-param name="line" select="concat('Caught by rule ''other'': record ', $record-no, ' (', string-join((concat('event=', string(($event)[1]))), ' | '), ')')"/>
        </xsl:call-template>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- mcp_unread_fields: a field of the record no rule reads, logged once a stream (ignored_fields: left out on
       purpose); called by the rules that translate their records -->
  <xsl:template name="mcp_unread_fields">
    <xsl:if test="$log_unmapped_fields">
      <xsl:for-each select="data[@name][not(normalize-space(@name) = ('bytes_in', 'bytes_out', 'client_addr', 'client_port', 'conn_id', 'destination_key', 'destination_zone', 'event', 'policy', 'proto', 'sensor', 'server_addr', 'server_port', 'source_zone', 'timestamp', 'tls_ja3'))][descendant-or-self::data/@value[normalize-space(.)]]">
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
  <!-- Rule 'connected': records where event = CONNECT. Writes a Network/Connect event (TypeId from event) from
       client_addr, client_port, proto, server_addr, server_port, conn_id, source_zone, destination_zone,
       destination_key, tls_ja3, .... -->
  <xsl:template match="node()" mode="event_type_connected">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <xsl:apply-templates select="." mode="type_id"/>
        <Network>
          <Connect>
            <xsl:variable name="proto" select="data[normalize-space(@name)='proto']/@value[normalize-space(.)]"/>
            <Source>
              <xsl:apply-templates select="." mode="device"/>
              <TransportProtocol>
                <xsl:value-of select="if ($proto[1] = 'TCP') then 'TCP' else if ($proto[1] = 'UDP') then 'UDP' else 'Other'"/>
              </TransportProtocol>
              <xsl:apply-templates select="." mode="port"/>
              <xsl:sequence select="mcp:data('source_zone', data[normalize-space(@name)='source_zone']/@value)"/>
            </Source>
            <xsl:apply-templates select="." mode="destination"/>
            <xsl:sequence select="mcp:data('conn_id', data[normalize-space(@name)='conn_id']/@value)"/>
            <xsl:apply-templates select="." mode="data_tls_ja_3_to_bytes_out"/>
            <xsl:sequence select="mcp:data('proto', $proto)"/>
          </Connect>
        </Network>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'closed': records where event = DISCONNECT. Writes a Network/Close event (TypeId from event) from
       client_addr, client_port, proto, server_addr, server_port, conn_id, source_zone, destination_zone,
       destination_key, tls_ja3, .... -->
  <xsl:template match="node()" mode="event_type_closed">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <xsl:apply-templates select="." mode="type_id"/>
        <Network>
          <Close>
            <Source>
              <xsl:apply-templates select="." mode="device"/>
              <TransportProtocol>
                <xsl:value-of select="if ((data[normalize-space(@name)='proto']/@value)[1] = 'TCP') then 'TCP' else 'Other'"/>
              </TransportProtocol>
              <xsl:apply-templates select="." mode="port"/>
              <xsl:sequence select="mcp:data('source_zone', data[normalize-space(@name)='source_zone']/@value)"/>
            </Source>
            <xsl:apply-templates select="." mode="destination"/>
            <xsl:sequence select="mcp:data('conn_id', data[normalize-space(@name)='conn_id']/@value)"/>
            <xsl:apply-templates select="." mode="data_tls_ja_3_to_bytes_out"/>
            <xsl:sequence select="mcp:data('proto', data[normalize-space(@name)='proto']/@value)"/>
          </Close>
        </Network>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'other': records no other rule matches. Writes an Unknown event (TypeId from event) from conn_id, proto,
       source_zone, destination_zone, destination_key, tls_ja3, policy, bytes_in, bytes_out. -->
  <xsl:template match="node()" mode="event_type_other">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>
          <xsl:value-of select="if (data[normalize-space(@name)='event']/@value[normalize-space(.)]) then (data[normalize-space(@name)='event']/@value)[1] else 'other'"/>
        </TypeId>
        <Unknown>
          <xsl:sequence select="mcp:data('conn_id', data[normalize-space(@name)='conn_id']/@value)"/>
          <xsl:sequence select="mcp:data('proto', data[normalize-space(@name)='proto']/@value)"/>
          <xsl:sequence select="mcp:data('source_zone', data[normalize-space(@name)='source_zone']/@value)"/>
          <xsl:sequence select="mcp:data('destination_zone', data[normalize-space(@name)='destination_zone']/@value)"/>
          <xsl:sequence select="mcp:data('destination_key', data[normalize-space(@name)='destination_key']/@value)"/>
          <xsl:apply-templates select="." mode="data_tls_ja_3_to_bytes_out"/>
        </Unknown>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- event_time: shared by the rules 'connected', 'closed', 'other' -->
  <xsl:template match="node()" mode="event_time">
    <xsl:if test="data[normalize-space(@name)='timestamp']/@value[normalize-space(.)]">
      <EventTime>
        <TimeCreated>
          <xsl:value-of select="stroom:format-date((let $v := (data[normalize-space(@name)='timestamp']/@value)[1] return if (normalize-space($v) = '') then '' else replace($v, '^\s*(\S(.*\S)?)\s*$', '$1', 's')), 'yyyy-MM-dd''T''HH:mm:ssX')"/>
        </TimeCreated>
      </EventTime>
    </xsl:if>
  </xsl:template>
  <!-- event_source: shared by the rules 'connected', 'closed', 'other' -->
  <xsl:template match="node()" mode="event_source">
    <EventSource>
      <System>
        <Name>Broker</Name>
        <Environment>Eval</Environment>
      </System>
      <Generator>Connection Broker</Generator>
      <xsl:if test="data[normalize-space(@name)='sensor']/@value[normalize-space(.)]">
        <Device>
          <HostName>
            <xsl:value-of select="(data[normalize-space(@name)='sensor']/@value)[1]"/>
          </HostName>
        </Device>
      </xsl:if>
      <xsl:variable name="client_port" select="data[normalize-space(@name)='client_port']/@value[normalize-space(.)]"/>
      <xsl:variable name="client_addr" select="data[normalize-space(@name)='client_addr']/@value[normalize-space(.)]"/>
      <xsl:if test="$client_addr or $client_port">
        <Client>
          <xsl:if test="$client_addr">
            <IPAddress>
              <xsl:value-of select="$client_addr[1]"/>
            </IPAddress>
          </xsl:if>
          <xsl:if test="$client_port">
            <Port>
              <xsl:value-of select="$client_port[1]"/>
            </Port>
          </xsl:if>
        </Client>
      </xsl:if>
      <xsl:variable name="server_port" select="data[normalize-space(@name)='server_port']/@value[normalize-space(.)]"/>
      <xsl:variable name="server_addr" select="data[normalize-space(@name)='server_addr']/@value[normalize-space(.)]"/>
      <xsl:if test="$server_addr or $server_port">
        <Server>
          <xsl:if test="$server_addr">
            <IPAddress>
              <xsl:value-of select="$server_addr[1]"/>
            </IPAddress>
          </xsl:if>
          <xsl:if test="$server_port">
            <Port>
              <xsl:value-of select="$server_port[1]"/>
            </Port>
          </xsl:if>
        </Server>
      </xsl:if>
    </EventSource>
  </xsl:template>
  <!-- type_id: shared by the rules 'connected', 'closed' -->
  <xsl:template match="node()" mode="type_id">
    <xsl:if test="data[normalize-space(@name)='event']/@value[normalize-space(.)]">
      <TypeId>
        <xsl:value-of select="(data[normalize-space(@name)='event']/@value)[1]"/>
      </TypeId>
    </xsl:if>
  </xsl:template>
  <!-- device: shared by the rules 'connected', 'closed' -->
  <xsl:template match="node()" mode="device">
    <xsl:if test="data[normalize-space(@name)='client_addr']/@value[normalize-space(.)]">
      <Device>
        <IPAddress>
          <xsl:value-of select="(data[normalize-space(@name)='client_addr']/@value)[1]"/>
        </IPAddress>
      </Device>
    </xsl:if>
  </xsl:template>
  <!-- port: shared by the rules 'connected', 'closed' -->
  <xsl:template match="node()" mode="port">
    <xsl:if test="data[normalize-space(@name)='client_port']/@value[normalize-space(.)]">
      <Port>
        <xsl:value-of select="(data[normalize-space(@name)='client_port']/@value)[1]"/>
      </Port>
    </xsl:if>
  </xsl:template>
  <!-- destination: shared by the rules 'connected', 'closed' -->
  <xsl:template match="node()" mode="destination">
    <xsl:variable name="server_port" select="data[normalize-space(@name)='server_port']/@value[normalize-space(.)]"/>
    <xsl:variable name="server_addr" select="data[normalize-space(@name)='server_addr']/@value[normalize-space(.)]"/>
    <xsl:if test="$server_addr or $server_port or data[normalize-space(@name)='destination_zone']/@value[normalize-space(.)] or data[normalize-space(@name)='destination_key']/@value[normalize-space(.)]">
      <Destination>
        <xsl:if test="$server_addr">
          <Device>
            <IPAddress>
              <xsl:value-of select="$server_addr[1]"/>
            </IPAddress>
          </Device>
        </xsl:if>
        <xsl:if test="$server_port">
          <Port>
            <xsl:value-of select="$server_port[1]"/>
          </Port>
        </xsl:if>
        <xsl:sequence select="mcp:data('destination_zone', data[normalize-space(@name)='destination_zone']/@value)"/>
        <xsl:sequence select="mcp:data('destination_key', data[normalize-space(@name)='destination_key']/@value)"/>
      </Destination>
    </xsl:if>
  </xsl:template>
  <!-- data_tls_ja_3_to_bytes_out: shared by the rules 'connected', 'closed', 'other' -->
  <xsl:template match="node()" mode="data_tls_ja_3_to_bytes_out">
    <xsl:sequence select="mcp:data('tls_ja3', data[normalize-space(@name)='tls_ja3']/@value)"/>
    <xsl:sequence select="mcp:data('policy', data[normalize-space(@name)='policy']/@value)"/>
    <xsl:sequence select="mcp:data('bytes_in', data[normalize-space(@name)='bytes_in']/@value)"/>
    <xsl:sequence select="mcp:data('bytes_out', data[normalize-space(@name)='bytes_out']/@value)"/>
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
