export function GET(){ return Response.json({ok:true,servico:"converter",timestamp:new Date().toISOString()},{headers:{"Cache-Control":"no-store"}}); }
