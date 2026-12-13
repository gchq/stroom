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
    <xsl:variable name="action" select="*[normalize-space(@key)='action'][normalize-space(.)]"/>
    <xsl:variable name="event_type" select="*[normalize-space(@key)='event_type'][normalize-space(.)]"/>
    <xsl:choose>
      <xsl:when test="mcp:values($event_type) = 'TRAFFIC' and mcp:values($action) = 'ALLOW'">
        <xsl:apply-templates select="." mode="event_type_traffic_permitted"/>
      </xsl:when>
      <xsl:when test="mcp:values($event_type) = 'LOGIN'">
        <xsl:apply-templates select="." mode="event_type_login"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:apply-templates select="." mode="event_type_other"/>
        <xsl:call-template name="mcp_log_kind">
          <xsl:with-param name="group" select="concat('other|', string-join((string(($event_type)[1]), string(($action)[1])), '|'))"/>
          <xsl:with-param name="line" select="concat('Kept as Unknown by rule ''other'': record ', $record-no, ' (', string-join((concat('event_type=', string(($event_type)[1])), concat('action=', string(($action)[1]))), ' | '), ')')"/>
        </xsl:call-template>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>
  <!-- mcp_unread_fields: a field of the record no rule reads, logged once a stream (ignored_fields: left out on
       purpose); called by the rules that translate their records -->
  <xsl:template name="mcp_unread_fields">
    <xsl:if test="$log_unmapped_fields">
      <xsl:for-each select="*[@key][not(normalize-space(@key) = ('action', 'bytes_received', 'bytes_sent', 'device', 'dst_ip', 'dst_port', 'event_type', 'message', 'protocol', 'rule_id', 'severity', 'src_ip', 'src_port', 'timestamp', 'username'))][normalize-space(string(.))]">
        <xsl:variable name="mcp_unread" select="concat('mcp-unread:', @key)"/>
        <xsl:if test="not(string(stroom:get($mcp_unread)))">
          <xsl:value-of select="stroom:put($mcp_unread, 'y')"/>
          <xsl:sequence select="stroom:log('WARN', concat('No rule reads field ', @key, ' (map it, or list it in ignored_fields to leave it out)'))"/>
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
  <!-- Rule 'traffic_permitted': records where event_type = TRAFFIC and action = ALLOW. Writes a Network/Permit event
       (TypeId from event_type) from src_ip, src_port, protocol, dst_ip, dst_port, severity, rule_id,
       bytes_sent, bytes_received. -->
  <xsl:template match="node()" mode="event_type_traffic_permitted">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <xsl:apply-templates select="." mode="type_id"/>
        <xsl:apply-templates select="." mode="description"/>
        <Network>
          <Permit>
            <Source>
              <xsl:if test="*[normalize-space(@key)='src_ip'][normalize-space(.)]">
                <Device>
                  <IPAddress>
                    <xsl:value-of select="(*[normalize-space(@key)='src_ip'])[1]"/>
                  </IPAddress>
                </Device>
              </xsl:if>
              <TransportProtocol>
                <xsl:value-of select="if ((*[normalize-space(@key)='protocol'])[1] = 'TCP') then 'TCP' else 'Other'"/>
              </TransportProtocol>
              <xsl:if test="*[normalize-space(@key)='src_port'][normalize-space(.)]">
                <Port>
                  <xsl:value-of select="(*[normalize-space(@key)='src_port'])[1]"/>
                </Port>
              </xsl:if>
            </Source>
            <xsl:variable name="dst_port" select="*[normalize-space(@key)='dst_port'][normalize-space(.)]"/>
            <xsl:variable name="dst_ip" select="*[normalize-space(@key)='dst_ip'][normalize-space(.)]"/>
            <xsl:if test="$dst_ip or $dst_port">
              <Destination>
                <xsl:if test="$dst_ip">
                  <Device>
                    <IPAddress>
                      <xsl:value-of select="$dst_ip[1]"/>
                    </IPAddress>
                  </Device>
                </xsl:if>
                <xsl:if test="$dst_port">
                  <Port>
                    <xsl:value-of select="$dst_port[1]"/>
                  </Port>
                </xsl:if>
              </Destination>
            </xsl:if>
            <xsl:sequence select="mcp:data('severity', *[normalize-space(@key)='severity'])"/>
            <xsl:sequence select="mcp:data('rule_id', *[normalize-space(@key)='rule_id'])"/>
            <xsl:sequence select="mcp:data('bytes_sent', *[normalize-space(@key)='bytes_sent'])"/>
            <xsl:sequence select="mcp:data('bytes_received', *[normalize-space(@key)='bytes_received'])"/>
            <xsl:sequence select="mcp:data('protocol', *[normalize-space(@key)='protocol'])"/>
          </Permit>
        </Network>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'login': records where event_type = LOGIN. Writes an Authenticate event (TypeId from event_type) from
       username, severity, protocol, action, rule_id, bytes_sent, bytes_received. -->
  <xsl:template match="node()" mode="event_type_login">
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <xsl:apply-templates select="." mode="type_id"/>
        <xsl:apply-templates select="." mode="description"/>
        <Authenticate>
          <Action>Logon</Action>
          <xsl:if test="*[normalize-space(@key)='username'][normalize-space(.)]">
            <User>
              <Id>
                <xsl:value-of select="(*[normalize-space(@key)='username'])[1]"/>
              </Id>
            </User>
          </xsl:if>
          <xsl:apply-templates select="." mode="data_severity_to_bytes_received"/>
        </Authenticate>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- Rule 'other': records no other rule matches. Writes an Unknown event (TypeId from event_type) from severity,
       protocol, action, rule_id, bytes_sent, bytes_received. Unknown on purpose: kept unknown for the test. -->
  <xsl:template match="node()" mode="event_type_other">
    <!-- other: EventDetail/Unknown on purpose: kept unknown for the test -->
    <Event>
      <xsl:apply-templates select="." mode="event_time"/>
      <xsl:apply-templates select="." mode="event_source"/>
      <EventDetail>
        <TypeId>
          <xsl:value-of select="if (*[normalize-space(@key)='event_type'][normalize-space(.)]) then (*[normalize-space(@key)='event_type'])[1] else 'other'"/>
        </TypeId>
        <xsl:apply-templates select="." mode="description"/>
        <Unknown>
          <xsl:apply-templates select="." mode="data_severity_to_bytes_received"/>
        </Unknown>
      </EventDetail>
    </Event>
  </xsl:template>
  <!-- event_time: shared by the rules 'traffic_permitted', 'login', 'other' -->
  <xsl:template match="node()" mode="event_time">
    <xsl:if test="*[normalize-space(@key)='timestamp'][normalize-space(.)]">
      <EventTime>
        <TimeCreated>
          <xsl:value-of select="stroom:format-date((let $v := (*[normalize-space(@key)='timestamp'])[1] return if (normalize-space($v) = '') then '' else replace($v, '^\s*(\S(.*\S)?)\s*$', '$1', 's')), 'yyyy-MM-dd''T''HH:mm:ssXXX')"/>
        </TimeCreated>
      </EventTime>
    </xsl:if>
  </xsl:template>
  <!-- event_source: shared by the rules 'traffic_permitted', 'login', 'other' -->
  <xsl:template match="node()" mode="event_source">
    <EventSource>
      <System>
        <Name>FortiOS firewall</Name>
        <Environment>TODO e.g. Prod</Environment>
      </System>
      <Generator>FortiOS firewall</Generator>
      <xsl:if test="*[normalize-space(@key)='device'][normalize-space(.)]">
        <Device>
          <HostName>
            <xsl:value-of select="(*[normalize-space(@key)='device'])[1]"/>
          </HostName>
        </Device>
      </xsl:if>
      <xsl:variable name="src_port" select="*[normalize-space(@key)='src_port'][normalize-space(.)]"/>
      <xsl:variable name="src_ip" select="*[normalize-space(@key)='src_ip'][normalize-space(.)]"/>
      <xsl:if test="$src_ip or $src_port">
        <Client>
          <xsl:if test="$src_ip">
            <IPAddress>
              <xsl:value-of select="$src_ip[1]"/>
            </IPAddress>
          </xsl:if>
          <xsl:if test="$src_port">
            <Port>
              <xsl:value-of select="$src_port[1]"/>
            </Port>
          </xsl:if>
        </Client>
      </xsl:if>
      <xsl:variable name="dst_port" select="*[normalize-space(@key)='dst_port'][normalize-space(.)]"/>
      <xsl:variable name="dst_ip" select="*[normalize-space(@key)='dst_ip'][normalize-space(.)]"/>
      <xsl:if test="$dst_ip or $dst_port">
        <Server>
          <xsl:if test="$dst_ip">
            <IPAddress>
              <xsl:value-of select="$dst_ip[1]"/>
            </IPAddress>
          </xsl:if>
          <xsl:if test="$dst_port">
            <Port>
              <xsl:value-of select="$dst_port[1]"/>
            </Port>
          </xsl:if>
        </Server>
      </xsl:if>
      <xsl:if test="*[normalize-space(@key)='username'][normalize-space(.)]">
        <User>
          <Id>
            <xsl:value-of select="(*[normalize-space(@key)='username'])[1]"/>
          </Id>
        </User>
      </xsl:if>
    </EventSource>
  </xsl:template>
  <!-- type_id: shared by the rules 'traffic_permitted', 'login' -->
  <xsl:template match="node()" mode="type_id">
    <xsl:if test="*[normalize-space(@key)='event_type'][normalize-space(.)]">
      <TypeId>
        <xsl:value-of select="(*[normalize-space(@key)='event_type'])[1]"/>
      </TypeId>
    </xsl:if>
  </xsl:template>
  <!-- description: shared by the rules 'traffic_permitted', 'login', 'other' -->
  <xsl:template match="node()" mode="description">
    <xsl:if test="*[normalize-space(@key)='message'][normalize-space(.)]">
      <Description>
        <xsl:value-of select="(*[normalize-space(@key)='message'])[1]"/>
      </Description>
    </xsl:if>
  </xsl:template>
  <!-- data_severity_to_bytes_received: shared by the rules 'login', 'other' -->
  <xsl:template match="node()" mode="data_severity_to_bytes_received">
    <xsl:sequence select="mcp:data('severity', *[normalize-space(@key)='severity'])"/>
    <xsl:sequence select="mcp:data('protocol', *[normalize-space(@key)='protocol'])"/>
    <xsl:sequence select="mcp:data('action', *[normalize-space(@key)='action'])"/>
    <xsl:sequence select="mcp:data('rule_id', *[normalize-space(@key)='rule_id'])"/>
    <xsl:sequence select="mcp:data('bytes_sent', *[normalize-space(@key)='bytes_sent'])"/>
    <xsl:sequence select="mcp:data('bytes_received', *[normalize-space(@key)='bytes_received'])"/>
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
