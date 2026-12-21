import keycloak from '../auth/keycloak'
import { transactionHistoryPath } from '../shared/transaction'

// These shapes follow the columns selected by CustomerService and WalletOperations.
export interface Customer { id: string; display_name: string; email: string; status: string; created_at: string; handle: string | null; phone?: string | null; account_number?: string | null }
export interface Recipient { handle: string | null; account_number: string | null; display_name: string; destination_wallet: string }
export interface BankAccount { account_number: string; bank_code: string; account_name: string; simulated: boolean }
export interface AssistantCitation { id: string; title: string }
export interface AssistantReply { answer: string; citations: AssistantCitation[] }
export interface Merchant { code: string; display_name: string; destination_wallet: string }
export interface Wallet { id: string; currency: string; status: string }
export interface BalanceBucket { id: string; currency: string; status: string; bucket: string; balance_minor: number }
export interface WalletDetail { walletId: string; currency: string; buckets: BalanceBucket[] }
export interface Transaction { id: string; reference: string; kind: string; status: string; amount_minor: number; currency: string; source_wallet: string | null; destination_wallet: string | null; created_at: string }
export interface FundingReceipt extends Transaction { authorization_url: string | null; simulated: boolean }
export interface TransactionDetail extends Transaction { updated_at: string | null; simulated: boolean; provider_reference: string | null }

const object = (value: unknown): value is Record<string, unknown> => typeof value === 'object' && value !== null && !Array.isArray(value)
const apiBaseUrl = (import.meta.env.VITE_API_BASE_URL ?? '').replace(/\/+$/, '')
const apiUrl = (path: string) => `${apiBaseUrl}${path}`
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
const strings = (value: Record<string, unknown>, keys: string[]) => keys.every((key) => typeof value[key] === 'string')
const customer = (v: unknown): v is Customer => object(v) && strings(v, ['id', 'display_name', 'email', 'status', 'created_at']) && (v.handle === null || typeof v.handle === 'string')
const nullableString = (v: unknown) => v === null || v === undefined || typeof v === 'string'
const recipient = (v: unknown): v is Recipient => object(v) && strings(v, ['display_name', 'destination_wallet']) && nullableString(v.handle) && nullableString(v.account_number) && uuid.test(v.destination_wallet as string)
const bankAccount = (v: unknown): v is BankAccount => object(v) && strings(v, ['account_number', 'bank_code', 'account_name']) && typeof v.simulated === 'boolean'
const phoneResponse = (v: unknown): v is { phone: string; account_number: string } => object(v) && strings(v, ['phone', 'account_number'])
const merchant = (v: unknown): v is Merchant => object(v) && strings(v, ['code', 'display_name', 'destination_wallet']) && uuid.test(v.destination_wallet as string)
const assistantReply = (v: unknown): v is AssistantReply => object(v) && typeof v.answer === 'string' && Array.isArray(v.citations) && v.citations.every((c) => object(c) && strings(c, ['id', 'title']))
const handleResponse = (v: unknown): v is { handle: string } => object(v) && typeof v.handle === 'string'
const wallet = (v: unknown): v is Wallet => object(v) && strings(v, ['id', 'currency', 'status'])
const bucket = (v: unknown): v is BalanceBucket => object(v) && strings(v, ['id', 'currency', 'status', 'bucket']) && Number.isSafeInteger(v.balance_minor)
const detail = (v: unknown): v is WalletDetail => object(v) && strings(v, ['walletId', 'currency']) && Array.isArray(v.buckets) && v.buckets.every(bucket)
const transaction = (v: unknown): v is Transaction => object(v) && strings(v, ['id', 'reference', 'kind', 'status', 'currency', 'created_at']) && Number.isSafeInteger(v.amount_minor) && (v.source_wallet === null || typeof v.source_wallet === 'string') && (v.destination_wallet === null || typeof v.destination_wallet === 'string')
const transferReceipt = (v: unknown): v is Transaction => transaction(v) && v.kind === 'TRANSFER'
const merchantPaymentReceipt = (v: unknown): v is Transaction => transaction(v) && v.kind === 'MERCHANT_PAYMENT'
const transactionDetail = (v: unknown): v is TransactionDetail => transaction(v) && object(v) && (v.updated_at === null || typeof v.updated_at === 'string') && (v.provider_reference === null || typeof v.provider_reference === 'string') && typeof v.simulated === 'boolean'
export class ApiError extends Error {
  status: number
  code?: string
  constructor(message: string, status: number, code?: string) { super(message); this.status = status; this.code = code }
}
const fundingReceipt = (v: unknown): v is FundingReceipt => transaction(v) && v.kind === 'FUNDING' && object(v) && (v.authorization_url === null || typeof v.authorization_url === 'string') && typeof v.simulated === 'boolean'
const arrayOf = <T>(guard: (v: unknown) => v is T) => (v: unknown): v is T[] => Array.isArray(v) && v.every(guard)

async function get<T>(path: string, guard: (value: unknown) => value is T, signal: AbortSignal, body?: object, idempotencyKey?: string, post = false, method?: 'PUT'): Promise<T> {
  try { await keycloak.updateToken(30) } catch { await keycloak.clearToken(); throw new Error('Your session could not be refreshed. Please sign in again.') }
  if (!keycloak.token) { keycloak.onAuthLogout?.(); throw new Error('Your session has expired. Please sign in again.') }
  let response: Response
  try { response = await fetch(apiUrl(path), { method: method ?? (body || post ? 'POST' : 'GET'), headers: { Authorization: `Bearer ${keycloak.token}`, Accept: 'application/json', ...(body ? { 'Content-Type': 'application/json' } : {}), ...(idempotencyKey ? { 'Idempotency-Key': idempotencyKey } : {}) }, body: body ? JSON.stringify(body) : undefined, signal }) }
  catch (error) { if (signal.aborted) throw error; throw new Error('The PayFlow API is unavailable. Check your connection and try again.', { cause: error }) }
  if (response.status === 401) { await keycloak.clearToken(); throw new Error('Your session is not authorized. Please sign in again.') }
  if (response.status === 403) throw new ApiError('You do not have permission to access this information.', 403)
  if (!response.ok) {
    let code: string | undefined
    try { const body: unknown = await response.json(); if (object(body) && typeof body.code === 'string') code = body.code } catch { /* Error responses may not contain JSON. */ }
    if (response.status === 404) throw new ApiError('We couldn’t find this information. Please try again or contact support.', 404, code)
    if (response.status === 409 && code === 'INSUFFICIENT_FUNDS') throw new ApiError('Insufficient available funds for this transfer.', response.status, code)
    throw new ApiError('We couldn’t complete your request. Please try again.', response.status, code)
  }
  let data: unknown
  try { data = await response.json() } catch { throw new Error('The PayFlow API returned an unexpected response.') }
  if (!guard(data)) throw new Error('The PayFlow API returned an unexpected response.')
  return data
}
export const getCustomer = (signal: AbortSignal) => get('/api/v1/customers', customer, signal)
export const registerHandle = (handle: string, signal: AbortSignal) => get('/api/v1/customers/handle', handleResponse, signal, { handle }, undefined, false, 'PUT')
export const registerPhone = (phone: string, signal: AbortSignal) => get('/api/v1/customers/phone', phoneResponse, signal, { phone }, undefined, false, 'PUT')
/** Name enquiry inside PayFlow: a handle, phone number or 10-digit account number. */
export const resolveRecipient = (query: string, signal: AbortSignal) => get('/api/v1/customers/recipients/resolve', recipient, signal, { recipient: query })
/** Bank name enquiry: who owns this account number at this bank. */
export const resolveBankAccount = (accountNumber: string, bankCode: string, signal: AbortSignal) => get('/api/v1/withdrawal-recipients/resolve', bankAccount, signal, { accountNumber, bankCode })
export const registerCustomer = (body: { displayName: string; email: string }, signal: AbortSignal) => get('/api/v1/customers', customer, signal, body)
export const getWallets = (signal: AbortSignal) => get('/api/v1/wallets', arrayOf(wallet), signal)
export const getWalletDetail = (id: string, signal: AbortSignal) => get(`/api/v1/wallets/${encodeURIComponent(id)}`, detail, signal)
export const getTransactions = (signal: AbortSignal) => get('/api/v1/transactions?page=0&size=5', arrayOf(transaction), signal)
export const getTransactionHistory = (page: number, size: number, status: string, reference: string, signal: AbortSignal) => {
  return get(transactionHistoryPath(page, size, status, reference), arrayOf(transaction), signal)
}
export const getTransactionDetail = (id: string, signal: AbortSignal) => get(`/api/v1/transactions/${encodeURIComponent(id)}`, transactionDetail, signal)
export const initializeFunding = (body: { walletId: string; amount: number; currency: 'NGN'; reference: string }, key: string, signal: AbortSignal) => get('/api/v1/fundings', fundingReceipt, signal, body, key)
export const verifyFunding = (id: string, signal: AbortSignal) => get(`/api/v1/fundings/${encodeURIComponent(id)}/verify`, fundingReceipt, signal, undefined, undefined, true)
export const sendTransfer = (body: { sourceWallet: string; destinationWallet: string; amount: number; currency: 'NGN'; reference: string }, key: string, signal: AbortSignal) => get('/api/v1/transfers', transferReceipt, signal, body, key)
export const getTransfer = (id: string, signal: AbortSignal) => get(`/api/v1/transactions/${encodeURIComponent(id)}`, transferReceipt, signal)
export const resolveMerchant = (code: string, signal: AbortSignal) => get('/api/v1/merchant-payments/resolve', merchant, signal, { code })
export const sendMerchantPayment = (body: { sourceWallet: string; destinationWallet: string; amount: number; currency: 'NGN'; reference: string }, key: string, signal: AbortSignal) => get('/api/v1/merchant-payments', merchantPaymentReceipt, signal, body, key)
export const getMerchantPayment = (id: string, signal: AbortSignal) => get(`/api/v1/transactions/${encodeURIComponent(id)}`, merchantPaymentReceipt, signal)
export const askAssistant = (message: string, history: { role: 'user' | 'assistant'; content: string }[], signal: AbortSignal) => get('/api/v1/customers/assistant', assistantReply, signal, { message, history })
