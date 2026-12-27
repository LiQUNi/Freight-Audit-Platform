-- V3 四域 + 过渡宿主：每个服务独立数据库与独立迁移/运行账号；不跨库授权。
CREATE DATABASE identity OWNER freight;
CREATE DATABASE document OWNER freight;
CREATE DATABASE audit OWNER freight;
CREATE DATABASE dispute OWNER freight;
CREATE DATABASE platform OWNER freight;
